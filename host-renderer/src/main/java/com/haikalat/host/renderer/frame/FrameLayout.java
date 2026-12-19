package com.haikalat.host.renderer.frame;

import com.haikalat.host.renderer.api.frame.CpuFrames;
import com.haikalat.host.renderer.api.frame.FrameCollector;
import com.haikalat.host.renderer.api.frame.FrameData.*;
import com.haikalat.host.renderer.api.frame.FrameDrawer;
import com.haikalat.host.renderer.api.frame.FrameWindow;
import com.haikalat.host.renderer.api.input.WorldInput;
import com.haikalat.host.renderer.graph.PassOrder;

import java.nio.IntBuffer;

import static com.haikalat.host.renderer.frame.FrameLayout.Pass.*;

/** A client tick borrows one frame. Foreign code can mutate what the next collection sees. */
public final class FrameLayout implements AutoCloseable {
    enum Pass { WORLD, LEVEL_LAST, HANDS, SCREENSHOT, OUTLINES, POST_EFFECT, UI, HUD, SURFACE, SAVING, TOASTS, FLUSH }

    private static final Pass[] PLAY = PassOrder.compile(
            WORLD, LEVEL_LAST, HANDS, SCREENSHOT, OUTLINES, POST_EFFECT, UI, HUD, SURFACE, SAVING, TOASTS, FLUSH);
    private static final Pass[] MENU = PassOrder.compile(UI, SURFACE, TOASTS, FLUSH);
    private static final long PAUSE_DELAY_MS = 500;

    /** Each interval publishes only value data. The adapter keeps all live callback handles. */
    private static final class Page {
        final int[] lightPixels = new int[16 * 16];
        final IntBuffer lightmap = IntBuffer.wrap(lightPixels).asReadOnlyBuffer();
        Lighting lighting;
        Scene scene;
        View view;
        WorldInput world;
        Hands hands;
        Arm arm;
        Ui ui;
        Hud hud;
        Surface surface;
        Present present;
    }

    private final CpuFrames<Page> pages = new CpuFrames<>(Page::new);
    private long ticket;
    private final Thread thread = Thread.currentThread();
    private final ScreenQuad quad = new ScreenQuad();
    private boolean active;
    private boolean closed;

    /** Only a decline before begin permits the caller to take its normal path. */
    public boolean render(Tick tick, FrameCollector in, FrameDrawer out) {
        checkThread();
        if (active || closed) return false;
        ticket = pages.acquire();
        active = true;
        try {
            out.begin();
            in.movement();
            if (in.enabled()) renderGame(tick, in, out);
            if (in.pie()) out.pie();
            pages.write(ticket).present = in.present();
            out.blit(consume().present, quad);
            in.frameTime(tick.startNs());
            if (tick.query()) out.finishQuery();
            present(out.window());
            return true;
        } finally {
            try {
                release(in, out);
            } finally {
                pages.release(ticket);
                active = false;
                if (closed) quad.close();
            }
        }
    }

    private Page consume() {
        pages.publish(ticket);
        return pages.read(ticket);
    }

    static void present(FrameWindow window) {
        if (!window.canSplit()) {
            window.nativeDisplay();
            return;
        }
        window.pollEvents();
        window.drainGraphics();
        window.swap();
        window.pollEvents();
        window.applyMode();
    }

    private static void release(FrameCollector in, FrameDrawer out) {
        try {
            out.release();
        } finally {
            in.release();
        }
    }

    private void checkThread() {
        if (Thread.currentThread() != thread) throw new IllegalStateException("Wrong client frame thread");
    }

    @Override public void close() {
        checkThread();
        closed = true;
        if (!active) quad.close();
    }

    private void renderGame(Tick tick, FrameCollector in, FrameDrawer out) {
        out.pre();
        Focus focus = in.focus();
        if (!focus.inactive() || focus.nowMs() - focus.lastActiveMs() > PAUSE_DELAY_MS) {
            in.focus(focus.nowMs(), focus.inactive());
        }

        // Pre and the focus change can both affect visibility before the first pass.
        pages.write(ticket).scene = in.scene();
        Scene scene = consume().scene;
        if (scene.visible()) draw(scene.world(tick) ? PLAY : MENU, scene, in, out);
        out.post();
        pages.resume(ticket);
    }

    private void draw(Pass[] passes, Scene scene, FrameCollector in, FrameDrawer out) {
        out.viewport(scene);
        for (var pass : passes) {
            switch (pass) {
                case WORLD -> world(scene, in, out);
                case LEVEL_LAST -> out.afterLevel(in.levelTicks());
                case HANDS -> hands(scene, in, out);
                case SCREENSHOT -> out.screenshot();
                case OUTLINES -> out.outlines();
                case POST_EFFECT -> { if (in.postEffect()) out.postEffect(scene.delta()); }
                case UI -> {
                    pages.resume(ticket).ui = in.ui();
                    out.beginUi(consume().ui);
                }
                case HUD -> { if (in.hasLevel()) hud(scene, in, out); }
                case SURFACE -> surface(scene, in, out);
                case SAVING -> { if (in.hasLevel()) out.saving(); }
                case TOASTS -> { if (scene.loaded()) out.toasts(); }
                case FLUSH -> out.endUi();
            }
        }
    }

    private void world(Scene scene, FrameCollector in, FrameDrawer out) {
        out.beginLevel();
        var page = pages.resume(ticket);
        page.lighting = in.lighting(scene.partial(), page.lightPixels);
        var light = consume();
        switch (light.lighting) {
            case UPLOAD -> out.uploadLight(light.lightmap.clear());
            case EXTERNAL -> out.externalLight(scene.partial());
            case UNCHANGED -> {}
        }
        pages.resume(ticket).view = in.camera(scene);
        View view = consume().view;
        out.project(view);
        int lightmap = out.lightmap(view.worldTime(), scene.uiPartial());
        pages.resume(ticket).world = in.world(view);
        var input = consume().world;
        if (input != null) out.world(input, lightmap);
    }

    private void hands(Scene scene, FrameCollector in, FrameDrawer out) {
        HandMode mode = in.handMode();
        if (mode == HandMode.NONE) return;
        // A hand FOV listener may sample depth while selecting the projection.
        out.clearDepth();
        if (mode == HandMode.PANORAMA) return;
        pages.resume(ticket).hands = in.hands(scene);
        Hands hands = consume().hands;
        out.beginHands(hands);
        try {
            if (hands.main()) arm(Side.MAIN, hands.mainSwing(), hands, scene, in, out);
            if (hands.off()) arm(Side.OFF, hands.offSwing(), hands, scene, in, out);
        } finally {
            out.endHands(hands);
        }
        if (hands.awake() && in.firstPerson()) out.screenEffects();
    }

    private void arm(Side side, float swing, Hands hands, Scene scene, FrameCollector in, FrameDrawer out) {
        pages.resume(ticket).arm = in.arm(side, swing, scene.partial());
        Arm arm = consume().arm;
        if (!out.handEvent(arm, hands, scene)) return;
        // Listeners may replace either item. Equip progress belongs to the event just dispatched.
        in.refreshItem(arm.side());
        out.arm(arm, hands, scene);
    }

    private void hud(Scene scene, FrameCollector in, FrameDrawer out) {
        pages.resume(ticket).hud = in.hud(scene);
        out.beginHud(consume().hud, scene.uiPartial());
        try {
            if (!out.hudEvent()) return;
            layers(in, out);
            out.afterHud();
        } finally {
            out.endHud();
        }
    }

    private static void layers(FrameCollector in, FrameDrawer out) {
        int count = in.layers();
        out.pushLayers();
        try {
            for (int index = 0; index < count; index++) {
                in.layer(index);
                if (out.layerEvent(index)) {
                    out.layer(index);
                    out.afterLayer(index);
                }
                out.advanceLayer();
            }
        } finally {
            out.popLayers();
        }
    }

    private void surface(Scene scene, FrameCollector in, FrameDrawer out) {
        pages.resume(ticket).surface = in.surface(scene.loaded());
        switch (consume().surface) {
            case OVERLAY -> out.overlay(scene);
            case SCREEN -> {
                out.screen(scene);
                if (in.narration()) out.narration();
            }
            case NONE -> {}
        }
    }
}

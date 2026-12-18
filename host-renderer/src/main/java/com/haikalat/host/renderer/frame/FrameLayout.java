package com.haikalat.host.renderer.frame;

import com.haikalat.host.renderer.api.frame.FrameCollector;
import com.haikalat.host.renderer.api.frame.FrameData.*;
import com.haikalat.host.renderer.api.frame.FrameDrawer;
import com.haikalat.host.renderer.graph.PassOrder;

import static com.haikalat.host.renderer.frame.FrameLayout.Pass.*;

/** A client tick borrows one frame. Foreign code can mutate what the next collection sees. */
public final class FrameLayout implements AutoCloseable {
    enum Pass { WORLD, LEVEL_LAST, HANDS, SCREENSHOT, OUTLINES, POST_EFFECT, UI, HUD, SURFACE, SAVING, TOASTS, FLUSH }

    private static final Pass[] PLAY = PassOrder.compile(
            WORLD, LEVEL_LAST, HANDS, SCREENSHOT, OUTLINES, POST_EFFECT, UI, HUD, SURFACE, SAVING, TOASTS, FLUSH);
    private static final Pass[] MENU = PassOrder.compile(UI, SURFACE, TOASTS, FLUSH);
    private static final long PAUSE_DELAY_MS = 500;

    private final Thread thread = Thread.currentThread();
    private final ScreenQuad quad = new ScreenQuad();
    private boolean active;
    private boolean closed;

    /** Only a decline before begin permits the caller to take its normal path. */
    public boolean render(Tick tick, FrameCollector in, FrameDrawer out) {
        checkThread();
        if (active || closed) return false;
        active = true;
        try {
            out.begin();
            if (in.enabled()) renderGame(tick, in, out);
            if (in.pie()) out.pie();
            out.blit(in.present(), quad);
            out.timing(tick);
            out.swap();
            return true;
        } finally {
            try {
                release(in, out);
            } finally {
                active = false;
                if (closed) quad.close();
            }
        }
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

    private static void renderGame(Tick tick, FrameCollector in, FrameDrawer out) {
        out.pre();
        Focus focus = in.focus();
        if (!focus.inactive() || focus.nowMs() - focus.lastActiveMs() > PAUSE_DELAY_MS) {
            out.focus(focus.nowMs(), focus.inactive());
        }

        // Pre and the focus change can both affect visibility before the first pass.
        Scene scene = in.scene();
        if (scene.visible()) draw(scene.world(tick) ? PLAY : MENU, scene, in, out);
        out.post();
    }

    private static void draw(Pass[] passes, Scene scene, FrameCollector in, FrameDrawer out) {
        out.viewport(scene);
        View view = null;
        for (var pass : passes) {
            switch (pass) {
                case WORLD -> view = world(scene, in, out);
                case LEVEL_LAST -> out.afterLevel(view, in.levelTicks());
                case HANDS -> hands(scene, view, in, out);
                case SCREENSHOT -> out.screenshot();
                case OUTLINES -> out.outlines();
                case POST_EFFECT -> { if (in.postEffect()) out.postEffect(scene.delta()); }
                case UI -> out.beginUi(in.ui());
                case HUD -> { if (in.hasLevel()) hud(scene, in, out); }
                case SURFACE -> surface(scene, in, out);
                case SAVING -> { if (in.hasLevel()) out.saving(); }
                case TOASTS -> { if (scene.loaded()) out.toasts(); }
                case FLUSH -> out.endUi();
            }
        }
    }

    private static View world(Scene scene, FrameCollector in, FrameDrawer out) {
        out.light(scene);
        View view = in.camera(scene);
        out.project(view);
        int lightmap = out.lightmap(view.worldTime(), scene.uiPartial());
        var input = in.world(view, lightmap);
        if (input != null) out.world(input);
        return view;
    }

    private static void hands(Scene scene, View view, FrameCollector in, FrameDrawer out) {
        HandMode mode = in.handMode();
        if (mode == HandMode.NONE) return;
        // A hand FOV listener may sample depth while selecting the projection.
        out.clearDepth();
        if (mode == HandMode.PANORAMA) return;
        Hands hands = in.hands(scene, view);
        out.beginHands(hands, view);
        try {
            if (hands.main()) arm(in.arm(Side.MAIN, hands.mainSwing(), scene.partial()), hands, scene, in, out);
            if (hands.off()) arm(in.arm(Side.OFF, hands.offSwing(), scene.partial()), hands, scene, in, out);
        } finally {
            out.endHands(hands);
        }
        if (hands.awake() && in.firstPerson()) out.screenEffects();
    }

    private static void arm(Arm arm, Hands hands, Scene scene, FrameCollector in, FrameDrawer out) {
        if (!out.handEvent(arm, hands, scene)) return;
        // Listeners may replace either item. Equip progress belongs to the event just dispatched.
        in.refreshItem(arm.side());
        out.arm(arm, hands, scene);
    }

    private static void hud(Scene scene, FrameCollector in, FrameDrawer out) {
        out.beginHud(in.hud(scene), scene.uiPartial());
        try {
            if (!out.hudEvent()) return;
            layers(in.layers(), out);
            out.afterHud();
        } finally {
            out.endHud();
        }
    }

    private static void layers(int count, FrameDrawer out) {
        out.pushLayers();
        try {
            for (int index = 0; index < count; index++) {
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

    private static void surface(Scene scene, FrameCollector in, FrameDrawer out) {
        switch (in.surface(scene.loaded())) {
            case OVERLAY -> out.overlay(scene);
            case SCREEN -> {
                out.screen(scene);
                if (in.narration()) out.narration();
            }
            case NONE -> {}
        }
    }
}

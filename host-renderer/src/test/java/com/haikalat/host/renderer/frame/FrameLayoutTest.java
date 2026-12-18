package com.haikalat.host.renderer.frame;

import com.haikalat.host.renderer.api.HostRenderer;
import com.haikalat.host.renderer.api.frame.FrameCollector;
import com.haikalat.host.renderer.api.frame.FrameData.*;
import com.haikalat.host.renderer.api.frame.FrameDrawer;
import com.haikalat.host.renderer.api.input.WorldInput;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import static org.junit.jupiter.api.Assertions.*;

class FrameLayoutTest {
    private static final Tick PLAY = new Tick(true, 37, true);
    private final HostRenderer.Frames frames = new HostRenderer.Frames();
    private final List<String> calls = new ArrayList<>();
    private final WorldInput world = (WorldInput) Proxy.newProxyInstance(WorldInput.class.getClassLoader(),
            new Class<?>[]{WorldInput.class}, (proxy, method, args) -> { throw new AssertionError(method); });
    private final View view = new View(true, new Matrix4f(), new Matrix4f(), new Matrix4f(), 49);
    private boolean enabled = true, loaded = true, visible = true, level = true;
    private boolean cancelHud, throwLayer, hide, reenter, skipAfterPre, changeSurface, panorama, closed;
    private boolean failRelease;
    private Surface surface = Surface.NONE;

    private final FrameCollector input = new FrameCollector() {
        public boolean enabled() { return enabled; }
        public Focus focus() { return new Focus(false, 1000, 101); }
        public Scene scene() {
            calls.add("scene");
            return new Scene(visible, loaded, level, 1280, 720, 42, 35, .3f, .2f, 1);
        }
        public View camera(Scene scene) { calls.add("camera"); return view; }
        public WorldInput world(View v, int lightmap) {
            calls.add("collect");
            assertSame(view, v);
            assertEquals(79, lightmap);
            return world;
        }
        public int levelTicks() { return 31; }
        public HandMode handMode() { return hide ? HandMode.NONE : panorama ? HandMode.PANORAMA : HandMode.VISIBLE; }
        public boolean firstPerson() { return true; }
        public Hands hands(Scene scene, View v) {
            calls.add("hands");
            assertSame(view, v);
            return new Hands(new Matrix4f(), true, 87, 0, 0, 0, true, true, 0, 0);
        }
        public Arm arm(Side side, float swing, float partial) {
            calls.add("sample" + side);
            return new Arm(side, swing, 1);
        }
        public void refreshItem(Side side) { calls.add("refresh" + side); }
        public boolean postEffect() { calls.add("effect?"); return true; }
        public Ui ui() { calls.add("ui"); return new Ui(640, 360, 20000); }
        public boolean hasLevel() { return level; }
        public Hud hud(Scene scene) { calls.add("hud"); return new Hud(0, true); }
        public int layers() { calls.add("layers"); return 2; }
        public Surface surface(boolean ready) { calls.add("surface"); return surface; }
        public boolean narration() { return !closed; }
        public boolean pie() { return true; }
        public Present present() { calls.add("present"); return new Present(1280, 720, 19); }
        public void release() { calls.add("releaseInput"); }
    };

    private final FrameDrawer output = new FrameDrawer() {
        public void begin() { calls.add("begin"); }
        public void pre() {
            calls.add("pre");
            if (skipAfterPre) visible = false;
            if (reenter) assertFalse(frames.render(PLAY, input, this));
        }
        public void focus(long nowMs, boolean pause) { calls.add("focus"); }
        public void viewport(Scene scene) { calls.add("viewport"); }
        public void light(Scene scene) { calls.add("light"); }
        public void project(View view) { calls.add("project"); }
        public int lightmap(long time, float partial) { calls.add("map"); assertEquals(49, time); return 79; }
        public void world(WorldInput captured) { calls.add("world"); assertSame(world, captured); }
        public void afterLevel(View view, int ticks) {
            calls.add("last");
            assertEquals(31, ticks);
            if (changeSurface) hide = true;
        }
        public void clearDepth() { calls.add("clear"); }
        public void beginHands(Hands hands, View view) { calls.add("beginHands"); }
        public boolean handEvent(Arm arm, Hands hands, Scene scene) {
            calls.add("hand" + arm.side());
            return arm.side() == Side.OFF;
        }
        public void arm(Arm arm, Hands hands, Scene scene) { calls.add("arm" + arm.side()); }
        public void endHands(Hands hands) { calls.add("endHands"); }
        public void screenEffects() { calls.add("effects"); }
        public void screenshot() { calls.add("shot"); }
        public void outlines() { calls.add("outline"); }
        public void postEffect(float delta) { calls.add("postEffect"); }
        public void beginUi(Ui ui) { calls.add("beginUi"); }
        public void beginHud(Hud hud, float partial) { calls.add("beginHud"); }
        public boolean hudEvent() { calls.add("hudPre"); return !cancelHud; }
        public void pushLayers() { calls.add("push"); }
        public boolean layerEvent(int index) { calls.add("layer" + index); return index == 1; }
        public void layer(int index) {
            calls.add("draw" + index);
            if (throwLayer) throw new IllegalStateException("foreign draw");
            if (changeSurface) surface = Surface.SCREEN;
        }
        public void afterLayer(int index) { calls.add("after" + index); }
        public void advanceLayer() { calls.add("advance"); }
        public void popLayers() { calls.add("pop"); }
        public void afterHud() { calls.add("hudPost"); }
        public void endHud() { calls.add("endHud"); }
        public void overlay(Scene scene) { calls.add("overlay"); }
        public void screen(Scene scene) { calls.add("screen"); }
        public void narration() { calls.add("narrate"); }
        public void saving() { calls.add("saving"); }
        public void toasts() { calls.add("toasts"); }
        public void endUi() { calls.add("flush"); }
        public void post() { calls.add("post"); }
        public void pie() { calls.add("pie"); }
        public void blit(Present target, Quad quad) { calls.add("blit"); assertEquals(19, target.color()); }
        public void timing(Tick tick) { calls.add("timing"); assertEquals(37, tick.startNs()); }
        public void swap() { calls.add("swap"); }
        public void release() {
            calls.add("releaseOutput");
            if (failRelease) throw new IllegalStateException("release failed");
        }
    };

    private void order(String expected) { assertEquals(List.of(expected.split(" ")), calls); }

    @Test void collectsAtBarriersAndPreservesCancellationAndLayerDepth() {
        reenter = true;
        assertTrue(frames.render(PLAY, input, output));
        order("begin pre focus scene viewport light camera project map collect world last clear hands "
                + "beginHands sampleMAIN handMAIN sampleOFF handOFF "
                + "refreshOFF armOFF endHands effects shot outline effect? postEffect "
                + "ui beginUi hud beginHud hudPre layers push layer0 advance layer1 draw1 after1 advance "
                + "pop hudPost endHud surface saving toasts flush post pie present blit timing swap releaseOutput releaseInput");
    }

    @Test void foreignChangesAreSeenBeforeTheNextPass() {
        changeSurface = true;
        assertTrue(frames.render(PLAY, input, output));
        assertFalse(calls.contains("beginHands"));
        assertTrue(calls.contains("screen"));
        assertEquals("narrate", calls.get(calls.indexOf("screen") + 1));
    }

    @Test void cancelledHudKeepsScreenAndDoesNotDispatchPost() {
        cancelHud = true;
        surface = Surface.SCREEN;
        assertTrue(frames.render(PLAY, input, output));
        assertFalse(calls.contains("layers"));
        assertFalse(calls.contains("hudPost"));
        assertTrue(calls.containsAll(List.of("endHud", "screen", "narrate", "saving", "swap")));
    }

    @Test void panoramaClearsWithoutSamplingHandsAndClosedScreenSkipsNarration() {
        panorama = closed = true;
        surface = Surface.SCREEN;
        assertTrue(frames.render(PLAY, input, output));
        assertTrue(calls.containsAll(List.of("clear", "screen", "swap")));
        assertFalse(calls.contains("hands"));
        assertFalse(calls.contains("narrate"));
    }

    @Test void loadingOverlayNeedsNoLevelOrHud() {
        loaded = level = false;
        surface = Surface.OVERLAY;
        assertTrue(frames.render(PLAY, input, output));
        order("begin pre focus scene viewport ui beginUi surface overlay flush "
                + "post pie present blit timing swap releaseOutput releaseInput");
    }

    @Test void renderLevelFalseStillPresentsMenu() {
        surface = Surface.SCREEN;
        assertTrue(frames.render(new Tick(false, 37, false), input, output));
        order("begin pre focus scene viewport ui beginUi surface screen narrate toasts flush "
                + "post pie present blit timing swap releaseOutput releaseInput");
    }

    @Test void disabledFrameSkipsGameEventsAndPreCanAlsoDisableDrawing() {
        enabled = false;
        assertTrue(frames.render(PLAY, input, output));
        order("begin pie present blit timing swap releaseOutput releaseInput");
        calls.clear();
        enabled = skipAfterPre = true;
        assertTrue(frames.render(PLAY, input, output));
        order("begin pre focus scene post pie present blit timing swap releaseOutput releaseInput");
    }

    @Test void exceptionReleasesResourcesWithoutSubmissionOrReplay() {
        throwLayer = true;
        assertThrows(IllegalStateException.class, () -> frames.render(PLAY, input, output));
        assertEquals(List.of("pop", "endHud", "releaseOutput", "releaseInput"),
                calls.subList(calls.size() - 4, calls.size()));
        assertFalse(calls.contains("swap"));
        throwLayer = false;
        assertTrue(frames.render(PLAY, input, output));
    }

    @Test void failedDrawerReleaseStillReleasesTheInputAndResetsTheLayout() {
        failRelease = true;
        assertThrows(IllegalStateException.class, () -> frames.render(PLAY, input, output));
        assertEquals("releaseInput", calls.getLast());
        failRelease = false;
        assertTrue(frames.render(PLAY, input, output));
    }

    @Test void rejectsWrongThreadAndClosedFramesBeforeCallbacks() throws Exception {
        var call = new FutureTask<>(() -> frames.render(PLAY, input, output));
        Thread.ofPlatform().start(call);
        assertInstanceOf(IllegalStateException.class, assertThrows(ExecutionException.class, call::get).getCause());
        frames.close();
        frames.close();
        assertFalse(frames.render(PLAY, input, output));
        assertTrue(calls.isEmpty());
    }
}

package com.haikalat.host.renderer.api.frame;

import com.haikalat.host.renderer.api.frame.FrameData.*;
import com.haikalat.host.renderer.api.input.WorldInput;

import java.nio.IntBuffer;

/** Native leaves and external barriers. The frame layout owns sequencing and cancellation. */
public interface FrameDrawer {
    /** Final screen draw leaves the VAO unbound. The platform must invalidate any binding cache. */
    @FunctionalInterface interface Quad { void draw(); }

    void begin();
    void pre();
    void viewport(Scene scene);

    void beginLevel();
    void uploadLight(IntBuffer rgba);
    void externalLight(float partial);
    void project(View view);
    int lightmap(long worldTime, float partial);
    void world(WorldInput input, int lightmap);
    void afterLevel(int ticks);

    void clearDepth();
    void beginHands(Hands hands);
    boolean handEvent(Arm arm, Hands hands, Scene scene);
    void arm(Arm arm, Hands hands, Scene scene);
    void endHands(Hands hands);
    void screenEffects();

    void screenshot();
    void outlines();
    void postEffect(float delta);

    void beginUi(Ui ui);
    void beginHud(Hud hud, float partial);
    boolean hudEvent();
    void pushLayers();
    boolean layerEvent(int index);
    void layer(int index);
    void afterLayer(int index);
    void advanceLayer();
    void popLayers();
    void afterHud();
    void endHud();

    void overlay(Scene scene);
    void screen(Scene scene);
    void narration();
    void saving();
    void toasts();
    void endUi();

    void post();
    void pie();
    void blit(Present target, Quad quad);
    void finishQuery();
    FrameWindow window();

    void release();
}

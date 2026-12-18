package com.haikalat.host.renderer.api.frame;

import com.haikalat.host.renderer.api.frame.FrameData.*;
import com.haikalat.host.renderer.api.input.WorldInput;

/** Samples client data at the last safe boundary. No draw, swap or event replay. */
public interface FrameCollector {
    boolean enabled();
    Focus focus();
    Scene scene();

    View camera(Scene scene);
    WorldInput world(View view, int lightmap);
    int levelTicks();

    HandMode handMode();
    Hands hands(Scene scene, View view);
    Arm arm(Side side, float swing, float partial);
    void refreshItem(Side side);
    boolean firstPerson();

    boolean postEffect();
    Ui ui();
    boolean hasLevel();
    Hud hud(Scene scene);
    int layers();
    Surface surface(boolean loaded);
    boolean narration();

    boolean pie();
    Present present();

    void release();
}

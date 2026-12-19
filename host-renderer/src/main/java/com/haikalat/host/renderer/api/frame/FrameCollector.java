package com.haikalat.host.renderer.api.frame;

import com.haikalat.host.renderer.api.frame.FrameData.*;
import com.haikalat.host.renderer.api.input.WorldInput;

/** Samples client data at the last safe boundary. No draw, swap or event replay. */
public interface FrameCollector {
    void movement();
    boolean enabled();
    Focus focus();
    void focus(long nowMs, boolean pause);
    Scene scene();

    Lighting lighting(float partial, int[] rgba);
    View camera(Scene scene);
    WorldInput world(View view);
    int levelTicks();

    HandMode handMode();
    Hands hands(Scene scene);
    Arm arm(Side side, float swing, float partial);
    void refreshItem(Side side);
    boolean firstPerson();

    boolean postEffect();
    Ui ui();
    boolean hasLevel();
    Hud hud(Scene scene);
    int layers();
    void layer(int index);
    Surface surface(boolean loaded);
    boolean narration();

    boolean pie();
    Present present();
    void frameTime(long startNs);

    void release();
}

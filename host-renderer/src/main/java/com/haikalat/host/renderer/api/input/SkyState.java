package com.haikalat.host.renderer.api.input;

import org.joml.Vector3fc;
import org.joml.Vector4fc;

/** Page-owned environment samples and resource keys, without references to the live level. */
public record SkyState(Kind kind, Medium medium, boolean foggy, boolean hideSky, long timeMillis,
                       Vector3fc sky, Vector3fc horizon, Vector3fc underwater, Vector3fc clouds,
                       float cloudHeight, CloudQuality cloudQuality, float horizonOffset,
                       float timeOfDay, float sunAngle, float stars, Vector4fc sunrise, int moonPhase,
                       float rain, float thunder, float darken, float voidLight, float vision,
                       float waterVision, boolean spectator, boolean fireResistance, boolean nearFog,
                       float blindness, float darkness, float lookX,
                       int sun, int moon, int endSky, int cloudTexture) {
    public enum Kind { NORMAL, END, NONE }
    public enum Medium { AIR, WATER, LAVA, POWDER_SNOW }
    public enum CloudQuality { OFF, FAST, FANCY }
}

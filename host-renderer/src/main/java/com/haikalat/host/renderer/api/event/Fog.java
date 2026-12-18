package com.haikalat.host.renderer.api.event;

public record Fog(float red, float green, float blue, float start, float end, boolean cylindrical) {
    public static final Fog NONE = new Fog(0, 0, 0, Float.MAX_VALUE / 2, Float.MAX_VALUE, false);
}

package com.haikalat.host.renderer.sky.fog;

import com.haikalat.host.renderer.scene.GameAngles;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.SkyState;
import org.joml.Vector3f;
import static com.haikalat.host.renderer.api.input.SkyState.Medium.*;

/** Color and distances are independent: extensions can change either without resampling biomes. */
public final class FogModel {
    private final Vector3f waterFrom = new Vector3f(), waterTo = new Vector3f(), color = new Vector3f();
    private long changed = Long.MIN_VALUE;

    public void sample(FrameInput view, SkyState sky) {
        if (sky.medium() != WATER) changed = Long.MIN_VALUE;
        switch (sky.medium()) {
            case WATER -> {
                if (changed == Long.MIN_VALUE) {
                    waterFrom.set(sky.underwater());
                    waterTo.set(waterFrom);
                    changed = sky.timeMillis();
                }
                color.set(waterFrom).lerp(waterTo, Math.clamp((sky.timeMillis() - changed) / 5000f, 0f, 1f));
                if (!waterTo.equals(sky.underwater())) {
                    waterFrom.set(color);
                    waterTo.set(sky.underwater());
                    changed = sky.timeMillis();
                }
            }
            case LAVA -> color.set(0.6f, 0.1f, 0);
            case POWDER_SNOW -> color.set(0.623f, 0.734f, 0.785f);
            case AIR -> {
                color.set(sky.horizon());
                float[] sunrise = sky.sunrise();
                if (view.radius() >= 4 && sunrise != null) {
                    float facing = sky.lookX() * (GameAngles.sin(sky.sunAngle()) > 0 ? -1 : 1);
                    if (facing > 0) {
                        float w = facing * sunrise[3];
                        color.mul(1 - w).add(sunrise[0] * w, sunrise[1] * w, sunrise[2] * w);
                    }
                }
                color.lerp(sky.sky(), 1 - (float)Math.pow(0.25f + 0.75f * view.radius() / 32f, 0.25));
                color.mul(1 - 0.5f * sky.rain(), 1 - 0.5f * sky.rain(), 1 - 0.4f * sky.rain());
                color.mul(1 - 0.5f * sky.thunder());
            }
        }
        if (sky.medium() != LAVA && sky.medium() != POWDER_SNOW) {
            float v = Math.clamp(sky.voidLight(), 0f, 1f);
            if (sky.blindness() > 0) v = 1 - sky.blindness();
            else if (sky.darkness() > 0) v = 1 - sky.darkness();
            color.mul(v * v);
        }
        float boss = sky.darken();
        color.mul(1 - 0.3f * boss, 1 - 0.4f * boss, 1 - 0.4f * boss);
        float vision = sky.medium() == WATER ? sky.waterVision() : sky.vision();
        if (vision > 0 && color.x > 0 && color.y > 0 && color.z > 0)
            color.mul(1 - vision + vision / Math.max(color.x, Math.max(color.y, color.z)));
    }

    public Fog range(SkyState s, boolean sky, float distance) {
        float far = sky ? distance : Math.max(32f, distance);
        float start, end;
        boolean cylinder = false;
        if (s.medium() == LAVA || s.medium() == POWDER_SNOW) {
            if (s.spectator()) { start = -8; end = far * 0.5f; }
            else if (s.medium() == POWDER_SNOW) { start = 0; end = 2; }
            else if (s.fireResistance()) { start = 0; end = 5; }
            else { start = 0.25f; end = 1; }
        } else if (s.blindness() > 0) {
            end = far + (5 - far) * s.blindness();
            start = sky ? 0 : end * 0.25f;
            if (sky) end *= 0.8f;
        } else if (s.darkness() > 0) {
            end = far + (15 - far) * s.darkness();
            start = sky ? 0 : end * 0.75f;
        } else if (s.medium() == WATER) {
            start = -8;
            end = 96 * Math.max(0.25f, s.waterVision()) * (s.nearFog() ? 0.85f : 1);
            cylinder = end > far;
            end = Math.min(end, far);
        } else if (s.foggy()) {
            start = far * 0.05f;
            end = Math.min(192, far) * 0.5f;
        } else {
            start = sky ? 0 : far - Math.clamp(far / 10, 4f, 64f);
            end = far;
            cylinder = true;
        }
        return new Fog(color.x, color.y, color.z, start, end, cylinder);
    }
}

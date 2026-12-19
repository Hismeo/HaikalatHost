package com.haikalat.host.minecraft.frame;

import com.haikalat.host.bootstrap.FrameGuard;
import com.haikalat.host.renderer.api.frame.FrameData.Lighting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import org.joml.Vector3f;

/** Tick-driven CPU lightmap. Only the 256 packed colors leave this sampler. */
final class LightmapSampler {
    private final float[] brightness = new float[16];
    private final Vector3f sky = new Vector3f(), color = new Vector3f(), scratch = new Vector3f();

    Lighting sample(Minecraft game, LightTexture map, float partial, int[] rgba) {
        if (!FrameGuard.splitLightmap() || map.getClass() != LightTexture.class) return Lighting.EXTERNAL;
        if (!map.updateLightTexture) return Lighting.UNCHANGED;
        map.updateLightTexture = false;
        var profiler = game.getProfiler();
        profiler.push("lightTex");
        try {
            fill(game, partial, map.blockLightRedFlicker + 1.5f, rgba);
            return Lighting.UPLOAD;
        } finally {
            profiler.pop();
        }
    }

    private void fill(Minecraft game, float partial, float blockScale, int[] rgba) {
        var level = game.level;
        var player = game.player;
        float daylight = level.getSkyDarken(1);
        float skyScale = level.getSkyFlashTime() > 0 ? 1 : daylight * .95f + .05f;
        sky.set(daylight, daylight, 1).lerp(scratch.set(1), .35f);
        float scale = game.options.darknessEffectScale().get().floatValue();
        var darkness = player.getEffect(MobEffects.DARKNESS);
        float blend = darkness == null ? 0 : darkness.getBlendFactor(player, partial) * scale;
        float pulse = Mth.cos((player.tickCount - partial) * (float) Math.PI * .025f);
        float shadow = Math.max(0, pulse * (.45f * blend)) * scale;
        float water = player.getWaterVision();
        float vision = player.hasEffect(MobEffects.NIGHT_VISION) ? GameRenderer.getNightVisionScale(player, partial)
                : water > 0 && player.hasEffect(MobEffects.CONDUIT_POWER) ? water : 0;
        float darken = game.gameRenderer.getDarkenWorldAmount(partial);
        var effects = level.effects();
        for (int i = 0; i < 16; i++) brightness[i] = LightTexture.getBrightness(level.dimensionType(), i);

        for (int row = 0; row < 16; row++) {
            float sun = brightness[row] * skyScale;
            for (int column = 0; column < 16; column++) {
                float block = brightness[column] * blockScale;
                color.set(block, block * ((block * .6f + .4f) * .6f + .4f), block * (block * block * .6f + .4f));
                boolean bright = effects.forceBrightLightmap();
                if (bright) {
                    color.lerp(scratch.set(.99f, 1.12f, 1), .25f);
                    clamp();
                } else {
                    color.add(scratch.set(sky).mul(sun)).lerp(scratch.set(.75f), .04f);
                    if (darken > 0) color.lerp(scratch.set(color).mul(.7f, .6f, .6f), darken);
                }
                // The dimension callback sees the original row order and may change gamma.
                effects.adjustLightmapColors(level, partial, daylight, blockScale, sun, column, row, color);
                float gamma = Math.max(0, game.options.gamma().get().floatValue() - blend);
                rgba[row * 16 + column] = finish(bright, vision, shadow, gamma);
            }
        }
    }

    private int finish(boolean bright, float vision, float shadow, float gamma) {
        if (vision > 0) {
            float peak = Math.max(color.x, Math.max(color.y, color.z));
            if (peak < 1) color.lerp(scratch.set(color).mul(1 / peak), vision);
        }
        if (!bright) {
            if (shadow > 0) color.add(-shadow, -shadow, -shadow);
            clamp();
        }
        color.lerp(scratch.set(curve(color.x), curve(color.y), curve(color.z)), gamma);
        color.lerp(scratch.set(.75f), .04f);
        clamp();
        color.mul(255);
        return 0xff000000 | (int) color.z << 16 | (int) color.y << 8 | (int) color.x;
    }

    private void clamp() {
        color.set(Mth.clamp(color.x, 0, 1), Mth.clamp(color.y, 0, 1), Mth.clamp(color.z, 0, 1));
    }

    private static float curve(float value) {
        float inverse = 1 - value;
        return 1 - inverse * inverse * inverse * inverse;
    }
}

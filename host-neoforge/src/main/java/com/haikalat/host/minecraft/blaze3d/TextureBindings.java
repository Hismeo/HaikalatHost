package com.haikalat.host.minecraft.blaze3d;

import com.mojang.blaze3d.platform.GlStateManager;
import static org.lwjgl.opengl.GL46C.*;

/** Refresh only bindings touched by direct GL. Updating the cache must not replay the bind. */
public final class TextureBindings {
    public static void synchronize(int units) {
        while (units != 0) {
            int unit = Integer.numberOfTrailingZeros(units);
            units &= units - 1;
            if (unit < GlStateManager.TEXTURES.length) {
                GlStateManager.TEXTURES[unit].binding = glGetIntegeri(GL_TEXTURE_BINDING_2D, unit);
            }
        }
    }

    private TextureBindings() {}
}

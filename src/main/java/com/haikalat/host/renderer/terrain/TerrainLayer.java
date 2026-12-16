package com.haikalat.host.renderer.terrain;

import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;

import java.util.function.Supplier;

/** A layer's identity also fixes its traversal direction and index source. */
public enum TerrainLayer {
    SOLID(RenderType::solid, GameRenderer::getRendertypeSolidShader, "solid"),
    CUTOUT_MIPPED(RenderType::cutoutMipped, GameRenderer::getRendertypeCutoutMippedShader, "cutout_mipped"),
    CUTOUT(RenderType::cutout, GameRenderer::getRendertypeCutoutShader, "cutout"),
    TRANSLUCENT(RenderType::translucent, GameRenderer::getRendertypeTranslucentShader, "translucent");

    // Merely describing a range or testing its budget must not initialize RenderType.
    private final Supplier<RenderType> type;
    private final Supplier<ShaderInstance> shader;
    private final String name;

    TerrainLayer(Supplier<RenderType> type, Supplier<ShaderInstance> shader, String name) {
        this.type = type;
        this.shader = shader;
        this.name = name;
    }

    public RenderType type() { return type.get(); }
    ShaderInstance shader() { return shader.get(); }
    String resourceName() { return name; }
    public boolean sorted() { return this == TRANSLUCENT; }

    public static TerrainLayer select(RenderType type, TerrainMode mode) {
        if (type == SOLID.type() && mode != TerrainMode.VANILLA) return SOLID;
        if (mode.cutouts()) {
            if (type == CUTOUT_MIPPED.type()) return CUTOUT_MIPPED;
            if (type == CUTOUT.type()) return CUTOUT;
        }
        if (mode.translucent() && type == TRANSLUCENT.type()) return TRANSLUCENT;
        return null;
    }
}

package com.haikalat.host.minecraft.blaze3d;

import com.haikalat.host.renderer.api.asset.Layer;
import net.minecraft.client.renderer.RenderType;

//TODO rendertypes to many
public final class Layers {
    public static Layer of(RenderType type) {
        if (type == RenderType.solid()) return Layer.SOLID;
        if (type == RenderType.cutoutMipped()) return Layer.CUTOUT_MIPPED;
        if (type == RenderType.cutout()) return Layer.CUTOUT;
        if (type == RenderType.translucent()) return Layer.TRANSLUCENT;
        if (type == RenderType.tripwire()) return Layer.TRIPWIRE;
        throw new IllegalArgumentException("Unsupported chunk material "+type);
    }

    public static RenderType of(Layer layer) {
        return switch (layer) {
            case SOLID -> RenderType.solid();
            case CUTOUT_MIPPED -> RenderType.cutoutMipped();
            case CUTOUT -> RenderType.cutout();
            case TRANSLUCENT -> RenderType.translucent();
            case TRIPWIRE -> RenderType.tripwire();
        };
    }

    private Layers() {}
}

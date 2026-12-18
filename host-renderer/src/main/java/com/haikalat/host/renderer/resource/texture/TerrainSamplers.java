package com.haikalat.host.renderer.resource.texture;

import com.haikalat.host.renderer.api.asset.Layer;
import com.kaleblangley.haikalat.backend.texture.Sampler;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import static org.lwjgl.opengl.GL46C.*;

/** Borrow atlas and lightmap storage. Own sampling state so an extension cannot change layer filtering. */
public final class TerrainSamplers implements AutoCloseable {
    private final Sampler mip = Sampler.create(new Sampler.Descriptor(GL_NEAREST_MIPMAP_LINEAR,
            GL_NEAREST, GL_REPEAT, GL_REPEAT));
    private final Sampler nearest = Sampler.nearestRepeat();
    private final Sampler light = Sampler.linearClampToEdge();

    public void begin(CommandBuffer commands, Layer layer, boolean mipmaps) {
        commands.bindSampler(0, mipmaps && layer != Layer.CUTOUT ? mip : nearest).bindSampler(1, light);
    }

    public void end(CommandBuffer commands) {
        commands.bindSampler(0, null).bindSampler(1, null);
    }

    @Override public void close() {
        mip.close();
        nearest.close();
        light.close();
    }
}

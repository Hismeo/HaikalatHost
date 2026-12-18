package com.haikalat.host.minecraft.access;

import com.haikalat.host.renderer.api.input.ParticleBatch;

public interface QuadAccess {
    void host$bounds(ParticleBatch.Quad data);
    void host$read(ParticleBatch.Quad data);
    int host$light(float tick);
}

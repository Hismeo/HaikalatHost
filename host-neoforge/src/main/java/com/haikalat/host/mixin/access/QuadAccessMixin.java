package com.haikalat.host.mixin.access;

import com.haikalat.host.minecraft.access.QuadAccess;
import com.haikalat.host.renderer.api.input.ParticleBatch;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SingleQuadParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(SingleQuadParticle.class)
abstract class QuadAccessMixin extends Particle implements QuadAccess {
    protected QuadAccessMixin(ClientLevel level, double x, double y, double z) { super(level,x,y,z); }
    @Shadow protected abstract float getU0();
    @Shadow protected abstract float getU1();
    @Shadow protected abstract float getV0();
    @Shadow protected abstract float getV1();
    @Shadow protected float quadSize;

    @Override public void host$bounds(ParticleBatch.Quad q) {
        q.age=age; q.lifetime=lifetime;
        q.x=x; q.y=y; q.z=z;
        q.size=quadSize;
    }

    @Override public int host$light(float tick) { return getLightColor(tick); }

    @Override public void host$read(ParticleBatch.Quad q) {
        q.x0=xo; q.y0=yo; q.z0=zo;
        q.oldRoll=oRoll; q.roll=roll;
        q.red=rCol; q.green=gCol; q.blue=bCol; q.alpha=alpha;
        q.u0=getU0(); q.u1=getU1(); q.v0=getV0(); q.v1=getV1();
    }
}

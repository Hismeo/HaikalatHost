package com.haikalat.host.renderer.particle;

import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.ParticleBatch;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.external.ExternalBarrier;
import com.haikalat.host.renderer.resource.mesh.GeometryBuffer;
import com.haikalat.host.renderer.particle.batch.BillboardCorners;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.Frustum;
import org.joml.Quaternionf;

public final class Particles implements ParticleBatch.Sink {
    private final GeometryBuffer geometry;
    private final Frustum frustum;
    private final ExternalBarrier gateway;
    private final BillboardCorners corners = new BillboardCorners();
    private final ParticleAppearance appearance = new ParticleAppearance();
    private final Quaternionf rotation = new Quaternionf();
    private FrameInput frame;
    private Fog fog;
    private Slot target;

    public Particles(GeometryBuffer geometry, Frustum frustum, ExternalBarrier gateway) {
        this.geometry=geometry;
        this.frustum=frustum;
        this.gateway=gateway;
    }

    public void collect(FrameInput f, Fog fog, ParticleBatch input, ParticleBatch.Pass pass) {
        this.frame=f;
        this.fog=fog;
        target=pass == ParticleBatch.Pass.ALL ? Slot.PARTICLES : Slot.MAIN;
        try {
            input.visit(pass,this);
        } finally {
            frame=null;
        }
    }

    @Override public boolean visible(double x0,double y0,double z0,double x1,double y1,double z1) {
        return frustum.visible(x0,y0,z0,x1,y1,z1);
    }

    @Override public boolean prepare(ParticleBatch.Quad q) {
        q.size=ParticleAppearance.size(q,frame.tick());
        // The culling box is centered on the current tick, not the interpolated vertex.
        double radius=Math.abs(q.size);
        return frustum.visible(q.x-radius,q.y-radius,q.z-radius,q.x+radius,q.y+radius,q.z+radius);
    }

    @Override public void accept(ParticleBatch.Quad q) {
        int planes = ParticleAppearance.planes(q);
        if (planes==0) return;
        float t = frame.tick();
        float x = (float)(q.x0+(q.x-q.x0)*t-frame.x());
        float y = (float)(q.y0+(q.y-q.y0)*t-frame.y());
        float z = (float)(q.z0+(q.z-q.z0)*t-frame.z());
        int color = appearance.color(q,t);
        int light=ParticleAppearance.light(q,t);
        float size=q.size;
        geometry.batch(target,q.blend ? Style.SMOKE : Style.PARTICLE,q.texture,fog);
        for (int plane=0; plane<planes; plane++) {
            ParticleAppearance.rotation(q,frame.rotation(),t,plane,rotation);
            corners.rotate(rotation,geometry.gpuParticles());
            if (geometry.gpuParticles()) {
                geometry.billboard(x,y,z,size,corners.unit(0),corners.unit(1),color,light,q.u0,q.v0,q.u1,q.v1);
                continue;
            }
            for (int i = 0; i < 4; i++) {
                var p = corners.vertex(i,size,x,y,z);
                geometry.vertex(p.x,p.y,p.z,color,i < 2 ? q.u1 : q.u0,i == 0 || i == 3 ? q.v1 : q.v0,light);
            }
        }
    }

    @Override public void beforeExtension() { gateway.beforeObject(); }
    @Override public void afterExtension() { gateway.returned(); }
}

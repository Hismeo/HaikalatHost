package com.haikalat.host.renderer.entity.layer;

import com.haikalat.host.renderer.api.input.EntityBatch.Tether;
import com.haikalat.host.renderer.scene.Color;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** Two strips with opposite slopes give the rope thickness from above and below. */
public final class Leash {
    private static final int STEPS = 24;
    private static final float WIDTH = .025f;
    private static final int DARK = Color.rgba(.5f*.7f,.4f*.7f,.3f*.7f,1f);
    private static final int LIGHT = Color.rgba(.5f,.4f,.3f,1f);

    public interface Vertex {
        void emit(float x,float y,float z,int color,float u,float v,int light);
    }

    private final Vertex sink;
    private final Matrix4f anchor = new Matrix4f();
    private final Vector3f point = new Vector3f();
    private final Pair a = new Pair(), b = new Pair();

    public Leash(Vertex sink) { this.sink = sink; }

    public void emit(Tether rope, int light, Matrix4fc base) {
        double angle = rope.bodyYaw * (float)(Math.PI/180) + Math.PI/2;
        double cos = Math.cos(angle), sin = Math.sin(angle);
        double x = cos*rope.offsetZ + sin*rope.offsetX;
        double z = sin*rope.offsetZ - cos*rope.offsetX;
        anchor.set(base).translate((float)x,(float)rope.offsetY,(float)z);
        float dx = (float)(rope.holderX-x), dy = (float)(rope.holderY-rope.offsetY), dz = (float)(rope.holderZ-z);
        float squared = dx*dx + dz*dz;
        float scale = squared > 1e-12f ? org.joml.Math.invsqrt(squared)*(WIDTH/2) : 0;
        float wx = scale>0 ? dz*scale : WIDTH/2;
        float wz = -dx*scale;

        for (int side=0; side<2; side++) {
            Pair prev = a, next = b;
            for (int i=0; i<=STEPS; i++) {
                int step = side == 0 ? i : STEPS-i;
                float t = step/(float)STEPS;
                next.x=dx*t;
                next.y=dy>0 ? dy*t*t : dy-dy*(1-t)*(1-t);
                next.z=dz*t;
                next.color=(step&1)==side ? DARK : LIGHT;
                next.light=interpolate(light,rope.holderLight,t);
                if (i>0) {
                    // Both triangles use the new pair's flat attributes in the strip.
                    // Stamp them on all four vertices for the shared, interpolated shader.
                    prev.color=next.color;
                    prev.light=next.light;
                    float high=side==0 ? WIDTH : 0;
                    emit(anchor,prev, wx,WIDTH-high, wz);
                    emit(anchor,next, wx,WIDTH-high, wz);
                    emit(anchor,next,-wx,high,-wz);
                    emit(anchor,prev,-wx,high,-wz);
                }
                Pair temp=prev;
                prev=next;
                next=temp;
            }
        }
    }

    private static int interpolate(int from,int to,float t) {
        int a=(from>>4)&15, b=(from>>20)&15;
        return ((int)(a+t*(((to>>4)&15)-a)) << 4) | ((int)(b+t*(((to>>20)&15)-b)) << 20);
    }

    private void emit(Matrix4fc pose, Pair p, float dx, float dy, float dz) {
        pose.transformPosition(p.x+dx, p.y+dy, p.z+dz, point);
        sink.emit(point.x,point.y,point.z,p.color,0,0,p.light);
    }

    private static final class Pair {
        float x,y,z;
        int light,color;
    }
}

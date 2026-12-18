package com.haikalat.host.renderer.entity.render;

import com.haikalat.host.renderer.scene.GameAngles;
import com.haikalat.host.renderer.api.input.EntityBatch.Kind;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import com.haikalat.host.renderer.api.input.EntityBatch.Motion;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

public final class Vehicles {
    private static final float DEG=(float)Math.PI/180;

    public static void paddles(State s, Motion motion) {
        oar(motion.pose.leftArm,s.leftStroke,false);
        oar(motion.pose.rightArm,s.rightStroke,true);
    }

    private static void oar(Vector3f joint, float stroke, boolean right) {
        float pull = (GameAngles.sin(-stroke)+1)*.5f;
        float turn = (GameAngles.sin(1-stroke)+1)*.5f;
        float pitch0 = (float)(-Math.PI/3), pitch1 = (float)(-Math.PI/12);
        float yaw = -(float)Math.PI/4 + turn*((float)Math.PI/2);
        joint.set(pitch0 + pull*(pitch1-pitch0),right ? (float)Math.PI-yaw : yaw,0);
    }

    public static void transform(State s, Matrix4fc base, Matrix4f out, Quaternionf q) {
        float time=s.hurt-s.tick;
        float impact=time>0 ? GameAngles.sin(time)*time*s.damage/10f*DEG : 0;
        if (s.kind==Kind.BOAT) {
            out.set(base).translate(0,.375f,0).rotate(q.rotationY((180-s.yaw)*DEG));
            if (time > 0) out.rotate(q.rotationX(impact));
            if (Math.abs(s.bubble)>=1e-5f) out.rotate(q.setAngleAxis(s.bubble*DEG,1,0,1));
            out.scale(-1,-1,1).rotate(q.rotationY(90*DEG));
        } else {
            long n=s.id*493286711L;
            n=n*n*4392167121L+n*98761L;
            out.set(base).translate(jitter(n>>16),jitter(n>>20),jitter(n>>24))
                    .translate(s.cartX,s.cartY,s.cartZ).translate(0,.375f,0)
                    .rotate(q.rotationY((180-s.cartYaw)*DEG)).rotate(q.rotationZ(-s.cartPitch*DEG));
            if (time > 0) out.rotate(q.rotationX(impact));
            out.scale(-1,-1,1);
        }
    }

    private static float jitter(long bits) { return (((bits&7)+.5f)/8-.5f)*.004f; }
    private Vehicles() {}
}

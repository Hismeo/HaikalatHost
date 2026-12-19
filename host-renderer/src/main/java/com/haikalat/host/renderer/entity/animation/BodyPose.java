package com.haikalat.host.renderer.entity.animation;

import com.haikalat.host.renderer.api.input.EntityBatch.Motion;
import com.haikalat.host.renderer.api.input.EntityBatch.Adjustment;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import com.haikalat.host.renderer.scene.GameAngles;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

import java.lang.invoke.MethodHandles;

public final class BodyPose {
    static {
        try {
            MethodHandles.lookup().ensureInitialized(JointPose.class);
        } catch (IllegalAccessException inaccessible) {
            throw new ExceptionInInitializerError(inaccessible);
        }
    }

    private static final float DEG=(float)Math.PI/180;

    public static float wrap(float a) { return a - (float)Math.floor((a+180)/360)*360; }
    public static float angle(float a, float b, float t) { return a+wrap(b-a)*t; }

    public static void motion(State s, Motion m) {
        m.tick=s.tick;
        m.body=angle(s.body0,s.body,s.tick);
        float head=angle(s.head0,s.head,s.tick);
        if (s.rider) {
            float vehicle=angle(s.vehicle0,s.vehicle,s.tick);
            float delta=Math.clamp(wrap(head-vehicle),-85,85);
            m.body=head-delta+(Math.abs(delta)>50?.2f*delta:0);
        }
        m.head=wrap((head-m.body)*(s.upsideDown?-1:1));
        m.pitch=s.upsideDown?-s.pitch:s.pitch;
        m.bob=s.bob;
        m.stride=s.sitting || !s.alive ? 0 : Math.min(s.stride,1);
        m.walk=s.sitting || !s.alive ? 0 : s.walk*(s.young?3:1);
        if (s.rig==Rig.CREEPER)
            s.whiten=((int)(s.swelling*10)&1)==0?0:Math.clamp(s.swelling,.5f,1f);
        JointPose.apply(s,m);
    }

    public static void apply(State s, Motion m, Matrix4fc base, Matrix4f out, Quaternionf q) {
        out.set(base);
        if (s.sleeping) out.translate(s.bedX,0,s.bedZ);
        out.scale(s.scale);
        if (m.rig==Rig.SQUID) {
            out.translate(0,.5f,0).rotate(q.rotationY((180-m.body)*DEG))
                    .rotate(q.rotationX(m.tilt)).rotate(q.rotationY(m.roll)).translate(0,-1.2f,0)
                    .scale(-1,-1,1).translate(0,-1.501f,0);
            return;
        }
        if (m.rig == Rig.STAND) {
            out.rotate(q.rotationY((180-m.body)*DEG));
            if (m.wobble != 0) out.rotate(q.rotationY(m.wobble));
            out.scale(-s.textureScale,-s.textureScale,s.textureScale).translate(0,-1.501f,0);
            return;
        }
        float yaw=s.adjustment==Adjustment.SHULKER ? m.body+180 : m.body;
        float rotation=yaw+(s.shaking?(float)Math.cos(s.age*3.25)*1.2566371f:0);
        if (!s.sleeping) out.rotate(q.rotationY((180-rotation)*DEG));
        if (s.death>0) {
            float factor=(float)Math.sqrt(Math.clamp((s.death+s.tick-1)*.08f,0,1));
            out.rotate(q.rotationZ(s.flip*factor*DEG));
        } else if (s.spinning) {
            out.rotate(q.rotationX((-90-s.pitch)*DEG)).rotate(q.rotationY(-75*m.bob*DEG));
        } else if (s.sleeping) {
            out.rotate(q.rotationY(s.bedAngle*DEG)).rotate(q.rotationZ(s.flip*DEG)).rotate(q.rotationY(270*DEG));
        } else if (s.upsideDown) {
            out.translate(0,(s.height+.1f)/s.scale,0).rotate(q.rotationZ((float)Math.PI));
        } else if (s.flight>0) {
            out.rotate(q.rotationX((-90-s.pitch)*s.flight*DEG)).rotate(q.rotationY(s.flightYaw));
        } else if (s.swim>0) {
            out.rotate(q.rotationX((-90-s.pitch)*s.swim*DEG)).translate(0,-s.swim,.3f*s.swim);
        }
        if (m.rig==Rig.COD || m.rig==Rig.SALMON) {
            out.rotate(q.rotationY(m.wobble));
            boolean salmon=m.rig==Rig.SALMON;
            if (salmon) out.translate(0,0,-.4f);
            if (s.beached) out.translate(salmon?.2f:.1f,.1f,salmon?0:-.1f).rotate(q.rotationZ(90*DEG));
        } else if (m.rig==Rig.GOLEM && m.wobble!=0) {
            out.rotate(q.rotationZ(m.wobble));
        }
        switch (s.adjustment) {
            case CAT -> {
                float amount=s.lean;
                if (amount>0) {
                    out.translate(.4f*amount,.15f*amount,.1f*amount).rotate(q.rotationZ(90*amount*DEG));
                    if (s.besideSleeper) out.translate(.15f*amount,0,0);
                }
            }
            case PHANTOM, FOX -> out.rotate(q.rotationX(s.turn*DEG));
            case DROWNED -> out.rotateAround(q.rotationX((-10-s.turn)*s.lean*DEG),0,s.height/2/s.scale,0);
            case SHULKER -> out.rotateAround(s.attachment,0,.5f,0);
            case PANDA -> panda(s,out,q);
            default -> { }
        }
        if (m.rig==Rig.CREEPER) {
            float pulse=1+GameAngles.sin(100*s.swelling)*s.swelling*.01f;
            float swell=Math.clamp(s.swelling,0,1);
            swell*=swell;
            swell*=swell;
            float width=(1+.4f*swell)*pulse;
            out.scale(-width,-(1+.1f*swell)/pulse,width);
        } else if (m.rig==Rig.SLIME || m.rig==Rig.MAGMA) {
            out.scale(-1,-1,1);
            if (m.rig==Rig.SLIME) out.scale(.999f).translate(0,.001f,0);
            float width=1/(1+m.squish/(s.size*.5f+1));
            out.scale(width*s.size,1/width*s.size,width*s.size);
        } else {
            float scale=switch(m.rig) {
                case GHAST -> 4.5f;
                case VILLAGER -> .9375f*s.ageScale;
                case SPIDER -> s.caveSpider?.7f:1;
                default -> s.textureScale;
            };
            if (s.adjustment==Adjustment.PHANTOM) scale=1+.15f*s.size;
            if (s.adjustment==Adjustment.WITHER) scale=s.size>0 ? 2-(s.size-s.tick)/220*.5f : 2;
            out.scale(-scale,-scale,scale);
            if (s.adjustment==Adjustment.PHANTOM) out.translate(0,1.3125f,.1875f);
        }
        out.translate(0,-1.501f,0);
    }

    private static void panda(State s,Matrix4f out,Quaternionf q) {
        if (s.rollTicks>0 && s.rollTicks<32) {
            int arc=s.rollTicks/8, step=s.rollTicks%8;
            float height=s.young?.3f:.8f;
            float start=90*arc+90f*step/7;
            float end=90*arc+90f*(step+1)/7;
            float pitch=step==7 ? start : start+s.tick*(end-start);
            float rise=switch(arc) {
                case 0 -> (height+.2f)*(pitch/90);
                case 1 -> height+.2f+(height-.2f)*(pitch-90)/90;
                case 2 -> height+height*(270-pitch)/90;
                default -> height*((360-pitch)/90);
            };
            out.translate(0,rise,0).rotate(q.rotationX(-pitch*DEG));
        }
        if (s.sit>0) {
            out.translate(0,.8f*s.sit,0).rotate(q.rotationX((s.turn+s.sit*90)*DEG)).translate(0,-s.sit,0);
            if (s.scared) {
                out.rotate(q.rotationY((float)(Math.cos(s.age*1.25)*Math.PI*.05f)*DEG));
                if (s.young) out.translate(0,.8f,.55f);
            }
        }
        if (s.lieBack>0) out.translate(0,(s.young?.5f:1.3f)*s.lieBack,0)
                .rotate(q.rotationX((s.turn+s.lieBack*180)*DEG));
    }

    private BodyPose() {}
}

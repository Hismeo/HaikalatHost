package com.haikalat.host.renderer.particle;

import com.haikalat.host.renderer.scene.GameAngles;
import com.haikalat.host.renderer.api.input.ParticleBatch.Facing;
import com.haikalat.host.renderer.api.input.ParticleBatch.Quad;
import com.haikalat.host.renderer.particle.batch.BillboardCorners;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

/** Pure render-time sampling. No color or orientation is written back into the simulation. */
final class ParticleAppearance {
    private final Vector3f rgb = new Vector3f();
    private final Vector3f end = new Vector3f();

    static float flameSize(float size, float age) { return size * (1 - age * age * .5f); }

    static int flameLight(int light, float age) {
        int block = (light & 255) + (int)(Math.clamp(age,0f,1f) * 15 * 16);
        return (light & 0x00ff0000) | Math.min(240,block);
    }

    static float size(Quad q,float tick) {
        float age=q.age+tick;
        return switch (q.sizing) {
            case FIXED -> q.size;
            case MARKER -> .5f;
            case GROW -> q.size*Math.clamp(age/q.lifetime*32,0f,1f);
            case SHRIEK -> q.size*Math.clamp(age/q.lifetime*.75f,0f,1f);
            case FLASH -> 7.1f*GameAngles.sin((age-1)*.25f*(float)Math.PI);
            case FLAME -> flameSize(q.size,age/q.lifetime);
            case LAVA -> {
                float ratio=age/q.lifetime;
                yield q.size*(1-ratio*ratio);
            }
            case PORTAL -> {
                float remaining=1-age/q.lifetime;
                yield q.size*(1-remaining*remaining);
            }
            case REVERSE -> q.size*(1-age/(q.lifetime*1.5f));
        };
    }

    static int light(Quad q,float tick) {
        return switch (q.lighting) {
            case SAMPLE, CUSTOM -> q.light;
            case FULL -> 0xf000f0;
            case BLOCK -> 240;
            case LAVA -> q.light & 0xff0000 | 240;
            case GLOW -> flameLight(q.light,(q.age+tick)/q.lifetime);
            case PORTAL -> {
                float age=(float)q.age/q.lifetime;
                age*=age;
                age*=age;
                int sky=Math.min(240,(q.light>>>16&255)+(int)(age*15*16));
                yield q.light&255 | sky<<16;
            }
        };
    }

    static int planes(Quad q) {
        if (q.twinkle && q.age >= q.lifetime / 3 && ((q.age + q.lifetime) / 3 & 1) != 0) return 0;
        return switch (q.facing) {
            case VIBRATION -> 2;
            case SHRIEK -> q.delay > 0 ? 0 : 2;
            default -> 1;
        };
    }

    int color(Quad q, float tick) {
        float age = q.age + tick, alpha = q.alpha;
        rgb.set(q.red,q.green,q.blue);
        switch (q.color) {
            case TRANSITION -> rgb.lerp(end.set(q.endRed,q.endGreen,q.endBlue),age/(q.lifetime+1f));
            case FLASH -> alpha = .6f - (age-1f)*.125f;
            case LIFETIME -> {
                if (Math.abs(q.endAlpha-q.startAlpha)<1e-5f) alpha=q.startAlpha;
                else {
                    float t=(age/q.lifetime-q.startTime)/(q.endTime-q.startTime);
                    alpha=q.startAlpha+Math.clamp(t,0f,1f)*(q.endAlpha-q.startAlpha);
                }
            }
            default -> { }
        }
        if (q.facing == Facing.SHRIEK) alpha=1-Math.clamp(age/q.lifetime,0f,1f);
        return BillboardCorners.rgba(rgb.x,rgb.y,rgb.z,alpha);
    }

    static void rotation(Quad q, Quaternionfc camera, float tick, int plane, Quaternionf result) {
        switch (q.facing) {
            case CAMERA -> result.set(camera);
            case Y_AXIS -> result.set(0,camera.y(),0,camera.w());
            case SHRIEK -> {
                if (plane==0) result.rotationX(-1.0472f);
                else result.rotationYXZ(-(float)Math.PI,1.0472f,0);
                return;
            }
            case VIBRATION -> {
                float yaw = q.oldYaw + (q.yaw-q.oldYaw)*tick;
                float pitch = q.oldPitch + (q.pitch-q.oldPitch)*tick + (float)(Math.PI*.5);
                float wave = GameAngles.sin((q.age+tick-(float)(2*Math.PI))*.05f)*2;
                result.rotationY(plane==0 ? yaw : yaw-(float)Math.PI).rotateX(plane==0 ? -pitch : pitch).rotateY(wave);
                return;
            }
        }
        if (q.roll!=0) result.rotateZ(q.oldRoll+(q.roll-q.oldRoll)*tick);
    }
}

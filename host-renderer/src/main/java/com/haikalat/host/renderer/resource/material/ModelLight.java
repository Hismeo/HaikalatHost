package com.haikalat.host.renderer.resource.material;

import org.joml.Matrix3f;
import org.joml.Matrix4fc;

/**
 * Lightmap lookups use bits 4..7 of each short. Store the exact directional brightness
 * in the other 24 bits for shaded models. Unshaded vertices may still carry fractional UVs.
 */
public final class ModelLight {
    public static final int LIGHT_MASK = 0x00f000f0;
    private static final float NORMAL_SCALE = 1f/127;
    private static final float DIRECTION_SCALE = 1f/(float)Math.sqrt(.2f*.2f + 1f + .7f*.7f);
    private static final float DX=.2f*DIRECTION_SCALE, DY=DIRECTION_SCALE, DZ=-.7f*DIRECTION_SCALE;

    /** Rotations and unit reflections already have a normal basis. Normalizing these
     * vectors again can move a component across a signed-byte truncation boundary. */
    public static boolean normalMatrix(Matrix4fc pose, Matrix3f target) {
        if ((pose.properties() & Matrix4fc.PROPERTY_ORTHONORMAL)!=0) {
            pose.get3x3(target);
            return true;
        }
        pose.normal(target);
        return false;
    }

    public static int pack(int light, float nx, float ny, float nz, boolean dark) {
        // Match signed normalized byte attributes, including truncation towards zero.
        float x=component(nx), y=component(ny), z=component(nz);
        float a=DX*x + DY*y + DZ*z;
        float b=-DX*x + (dark ? -DY : DY)*y - DZ*z;
        return light & LIGHT_MASK | attenuation(a,b);
    }

    /** The two opposing normals share quantization and their two dot products. */
    public static long pair(float nx,float ny,float nz,boolean dark) {
        float x=component(nx), y=component(ny), z=component(nz);
        float a=DX*x + DY*y + DZ*z;
        float b=-DX*x + (dark ? -DY : DY)*y - DZ*z;
        return Integer.toUnsignedLong(attenuation(a,b)) | (long)attenuation(-a,-b)<<32;
    }

    private static int attenuation(float a,float b) {
        float brightness=Math.min(1f,.4f+.6f*(Math.max(0,a)+Math.max(0,b)));
        if (brightness==1f) return 0;
        // Positive float bits are ordered. The range 0.4 .. 1 fits in 24 bits as a
        // distance from 1.0, even after reserving high bytes 0 for raw lightmap UVs.
        int code=0x3f800100 - Float.floatToRawIntBits(brightness);
        return code & 0xff0f | (code & 0xf0)<<12 | (code & 0xff0000)<<8;
    }

    private static float component(float value) {
        return (int)(Math.clamp(value,-1f,1f)*127)*NORMAL_SCALE;
    }

    private ModelLight() {}
}

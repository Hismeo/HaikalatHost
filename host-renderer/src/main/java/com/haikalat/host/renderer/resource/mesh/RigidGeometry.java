package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.resource.material.ModelLight;
import com.kaleblangley.haikalat.backend.vertex.VertexAttribute;
import com.kaleblangley.haikalat.backend.vertex.VertexLayout;
import com.kaleblangley.haikalat.backend.vertex.VertexSemantic;
import com.kaleblangley.haikalat.core.mesh.MeshData;
import org.joml.Matrix3f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

import java.nio.ByteBuffer;

/** Local position, texture coordinates and axis number. The six light values use the
 * same normal quantization as the streamed path, including for nonuniform scale. */
final class RigidGeometry {
    static final int INSTANCE_BYTES=76;
    static final VertexLayout LAYOUT=VertexLayout.interleaved(24,
            VertexAttribute.builder().index(0).size(3).semantic(VertexSemantic.POSITION).build(),
            VertexAttribute.builder().index(1).size(2).offsetBytes(12).semantic(VertexSemantic.TEXCOORD_0).build(),
            VertexAttribute.builder().index(2).size(1).offsetBytes(20).build());
    private final Matrix3f normals=new Matrix3f();
    private final Vector3f axis=new Vector3f();
    // A translated copy of a part reuses its six directional attenuations. The lightmap,
    // world-space translation and tint still belong to the individual instance.
    private final int[] orientations=new int[64*16];
    private int misses, skip;

    static MeshData bake(Geometry shape) { return bake(shape,null); }

    static MeshData bake(Geometry shape, Sprite atlas) {
        float[] source=shape.data();
        int faces=source.length/Geometry.STRIDE;
        if (faces==0) return null;
        float[] vertices=new float[faces*24];
        int[] indices=new int[faces*6];
        int v=0, index=0;
        for (int f=0;f<faces;f++) {
            int p=f*Geometry.STRIDE;
            int direction=direction(source[p],source[p+1],source[p+2]);
            if (direction<0) return null;
            for (int j=p+3;j<p+Geometry.STRIDE;j+=5) {
                System.arraycopy(source,j,vertices,v,5);
                if (atlas != null) {
                    vertices[v+3] = atlas.u(source[j+3]);
                    vertices[v+4] = atlas.v(source[j+4]);
                }
                vertices[v+5]=direction;
                v+=6;
            }
            int base=f*4;
            indices[index++]=base;
            indices[index++]=base+1;
            indices[index++]=base+2;
            indices[index++]=base+2;
            indices[index++]=base+3;
            indices[index++]=base;
        }
        return MeshData.indexed("rigid-part",vertices,indices,LAYOUT);
    }

    private static int direction(float x,float y,float z) {
        if (x==0 && y==0 && Math.abs(z)==1) return z>0?4:5;
        if (x==0 && z==0 && Math.abs(y)==1) return y>0?2:3;
        if (y==0 && z==0 && Math.abs(x)==1) return x>0?0:1;
        return -1;
    }

    void write(ByteBuffer out, Matrix4fc pose, int tint, int light, boolean dark) {
        write(out,pose,pose,tint,light,dark);
    }

    void write(ByteBuffer out, Matrix4fc pose, Matrix4fc basis, int tint, int light, boolean dark) {
        out.putFloat(pose.m00()).putFloat(pose.m01()).putFloat(pose.m02())
                .putFloat(pose.m10()).putFloat(pose.m11()).putFloat(pose.m12())
                .putFloat(pose.m20()).putFloat(pose.m21()).putFloat(pose.m22())
                .putFloat(pose.m30()).putFloat(pose.m31()).putFloat(pose.m32()).putInt(tint);
        int base=light & ModelLight.LIGHT_MASK;
        if (basis==null) {
            // Flat mask and emissive passes need no directional attenuation.
            for (int i=0;i<6;i++) out.putInt(base);
            return;
        }
        if (skip>0) {
            skip--;
            boolean unit=ModelLight.normalMatrix(basis,normals);
            for (int i=0;i<3;i++) {
                long pair=lights(i,dark,unit);
                out.putInt((int)pair | base).putInt((int)(pair>>>32) | base);
            }
            return;
        }
        int p=orientation(basis,dark);
        for (int i=p+10;i<p+16;i++) out.putInt(orientations[i] | base);
    }

    private long lights(int column, boolean dark, boolean unit) {
        normals.getColumn(column,axis);
        if (!unit && axis.lengthSquared()>1e-8f) axis.normalize();
        return ModelLight.pair(axis.x,axis.y,axis.z,dark);
    }

    private int orientation(Matrix4fc m, boolean dark) {
        int flags=0x100 | (dark ? 0x200 : 0) | (m.properties() & (Matrix4fc.PROPERTY_IDENTITY | Matrix4fc.PROPERTY_ORTHONORMAL));
        int a=bits(m.m00()), b=bits(m.m01()), c=bits(m.m02());
        int d=bits(m.m10()), e=bits(m.m11()), f=bits(m.m12());
        int g=bits(m.m20()), h=bits(m.m21()), j=bits(m.m22());
        int p=(((a*31+e)*31+j+b*17+g*13+f)*0x9e3779b9 >>> 26)*16;
        int[] table=orientations;
        if (table[p]==flags
                && table[p+1]==a && table[p+2]==b && table[p+3]==c
                && table[p+4]==d && table[p+5]==e && table[p+6]==f
                && table[p+7]==g && table[p+8]==h && table[p+9]==j) {
            misses=0;
            return p;
        }
        // A moving crowd often has no repeated orientation. Probe one part in 32
        // until the first hit, then let the rest of that run share the result.
        if (misses==31) skip=31;
        else misses++;
        boolean unit=ModelLight.normalMatrix(m,normals);
        for (int i=0;i<3;i++) {
            long pair=lights(i,dark,unit);
            table[p+10+i*2]=(int)pair;
            table[p+11+i*2]=(int)(pair>>>32);
        }
        table[p]=flags;
        table[p+1]=a; table[p+2]=b; table[p+3]=c;
        table[p+4]=d; table[p+5]=e; table[p+6]=f;
        table[p+7]=g; table[p+8]=h; table[p+9]=j;
        return p;
    }

    private static int bits(float x) { return Float.floatToRawIntBits(x); }
}

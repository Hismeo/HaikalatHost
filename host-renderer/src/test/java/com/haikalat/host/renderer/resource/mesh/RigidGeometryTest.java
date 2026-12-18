package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.resource.material.ModelLight;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class RigidGeometryTest {
    @Test void oppositeLightWordsMatchBothIndependentDirections() {
        var rng = new Random(775L);
        for (int i=0;i<4096;i++) {
            float x=rng.nextFloat()*2-1,y=rng.nextFloat()*2-1,z=rng.nextFloat()*2-1;
            boolean dark=(i&1)!=0;
            long pair=ModelLight.pair(x,y,z,dark);
            assertEquals(ModelLight.pack(0,x,y,z,dark),(int)pair);
            assertEquals(ModelLight.pack(0,-x,-y,-z,dark),(int)(pair>>>32));
        }
    }

    @Test void orientationReuseCannotLeakThePreviousLightmapOrDimension() {
        var data = ByteBuffer.allocate(RigidGeometry.INSTANCE_BYTES).order(ByteOrder.nativeOrder());
        var first = new Matrix4f().rotateX(.7f).scale(1,2,1);
        var writer = new RigidGeometry();
        var normal = new Matrix3f();
        var axis = new Vector3f();
        for (int i=0;i<64;i++) {
            var pose = new Matrix4f(first).translate(i,0,-i);
            if ((i&4)==0) pose.m21(.25f); // Collides with the unmodified transform.
            boolean dark=(i&8)!=0;
            int light=(i&15)<<4 | ((i+5)&15)<<20;
            writer.write(data.clear(),pose,-1,light,dark);
            pose.normal(normal);
            for (int side=0;side<6;side++) {
                axis.zero().setComponent(side/2,(side&1)==0 ? 1 : -1);
                normal.transform(axis).normalize();
                assertEquals(ModelLight.pack(light,axis.x,axis.y,axis.z,dark),data.getInt(52+4*side));
            }
        }
    }

    @Test void indicesAndLocalCoordinatesStayInTheOriginalOrder() {
        float[] data=new float[2*Geometry.STRIDE];
        data[0]=1;
        data[Geometry.STRIDE+2]=-1;
        for (int i=3;i<Geometry.STRIDE;i++) data[i]=data[i+Geometry.STRIDE]=i;
        var mesh=RigidGeometry.bake(new Geometry(data));
        assertNotNull(mesh);
        assertEquals(8,mesh.vertexCount());
        assertArrayEquals(new int[]{0,1,2,2,3,0,4,5,6,6,7,4},mesh.indices());
        float[] vertices=mesh.vertices();
        for (int i=0;i<8;i++) {
            assertEquals(i<4 ? 0f : 5f,vertices[i*6+5]);
            for (int j=0;j<5;j++) assertEquals((float)(3+5*(i%4)+j),vertices[i*6+j]);
        }
        data[1]=.1f;
        assertNull(RigidGeometry.bake(new Geometry(data)));
        assertNull(RigidGeometry.bake(Geometry.EMPTY));
    }

    @Test void signedByteLightingPreservesComponentsOfOrthonormalRotations() {
        var out=ByteBuffer.allocate(RigidGeometry.INSTANCE_BYTES).order(ByteOrder.nativeOrder());
        var writer=new RigidGeometry();
        var basis=new Matrix3f();
        for (int i=0;i<80;i++) {
            float angle=(float)(Math.PI*(i%7==0 ? .5 : i*.13));
            var rotation=new org.joml.Quaternionf().rotationX(angle);
            var pose=new Matrix4f().translate(i,0,0).rotate(rotation).scale(-1,1,1);
            assertTrue(ModelLight.normalMatrix(pose,basis));
            var expected=new Matrix3f().rotation(rotation).scale(-1,1,1);
            assertEquals(expected,basis);
            writer.write(out.clear(),pose,-1,0,false);
            for (int side=0;side<6;side++) {
                var v=new Vector3f().setComponent(side/2,(side&1)==0 ? 1 : -1);
                expected.transform(v);
                assertEquals(ModelLight.pack(0,v.x,v.y,v.z,false),out.getInt(52+4*side));
            }
            assertFalse(ModelLight.normalMatrix(pose.scale(1,2,3),basis));
        }
    }

    @Test void reflectedNonuniformPosesUseTheSameSixLightWordsAsTheCpuPath() {
        var out=ByteBuffer.allocate(RigidGeometry.INSTANCE_BYTES).order(ByteOrder.nativeOrder());
        var random=new Random(131);
        var writer=new RigidGeometry();
        for (int i=0;i<500;i++) {
            var pose=new Matrix4f().translate(random.nextFloat(),random.nextFloat(),random.nextFloat())
                    .rotateZYX(random.nextFloat(),random.nextFloat(),random.nextFloat())
                    .scale(-.1f-random.nextFloat(),.1f+random.nextFloat(),1);
            int tint=random.nextInt(), light=random.nextInt()&ModelLight.LIGHT_MASK;
            boolean dark=random.nextBoolean();
            writer.write(out.clear(),pose,tint,light,dark);
            assertEquals(RigidGeometry.INSTANCE_BYTES,out.position());
            assertEquals(tint,out.getInt(48));
            assertEquals(pose.m30(),out.getFloat(36));
            assertEquals(pose.m31(),out.getFloat(40));
            assertEquals(pose.m32(),out.getFloat(44));
            Matrix3f normal=pose.normal(new Matrix3f());
            for (int side=0;side<6;side++) {
                var v=new Vector3f().setComponent(side/2,(side&1)==0 ? 1 : -1);
                normal.transform(v).normalize();
                assertEquals(ModelLight.pack(light,v.x,v.y,v.z,dark),out.getInt(52+4*side));
            }
        }
    }
}

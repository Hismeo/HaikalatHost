package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.benchmark.api.BenchmarkPreset;
import com.haikalat.host.renderer.resource.material.ModelLight;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

/** A batch of poses copied to an instance stream. No rendering, native mapping or timer in the loop. */
public class PosePreset implements BenchmarkPreset {
    @Override public String id() { return "host-pose"; }
    protected boolean moving() { return false; }

    @Override public Workload open(String variant) {
        if (!variant.equals("default")) throw new IllegalArgumentException(variant);
        return new Batch(moving());
    }

    private static final class Batch implements Workload {
        private final Matrix4f[] transforms = new Matrix4f[1024];
        private final int[] colors = new int[transforms.length], lights = new int[transforms.length];
        private final ByteBuffer bytes = ByteBuffer.allocateDirect(transforms.length*76).order(ByteOrder.nativeOrder());
        private final RigidGeometry writer = new RigidGeometry();
        private final long expected;

        Batch(boolean moving) {
            Random rnd = new Random(148L);
            for (int i=0; i<transforms.length; i++) {
                // Repeated part orientations with unique translations, or a full frame of distinct poses.
                Matrix4f pose = transforms[i] = new Matrix4f();
                if (moving || i<16) {
                    pose.rotateZYX(rnd.nextFloat(),rnd.nextFloat(),rnd.nextFloat())
                            .scale(.5f+rnd.nextFloat(),-.5f-rnd.nextFloat(),1);
                } else pose.set(transforms[i&15]);
                pose.setTranslation(rnd.nextFloat()*100-50,rnd.nextFloat()*40-20,rnd.nextFloat()*90-45);
                colors[i]=rnd.nextInt();
                lights[i]=(rnd.nextInt(16)<<4) | (rnd.nextInt(16)<<20);
            }
            execute();
            long result = 1;
            var normal = new Matrix3f();
            var direction = new Vector3f();
            for (int i=0; i<transforms.length; i++) {
                var pose = transforms[i];
                int base = i*76;
                for (int c=0; c<4; c++) for (int r=0; r<3; r++) {
                    if (bytes.getFloat(base+12*c+4*r)!=pose.get(c,r)) throw new AssertionError("Instance transform");
                }
                if (bytes.getInt(base+48)!=colors[i]) throw new AssertionError("Instance color");
                pose.normal(normal);
                for (int side=0;side<6;side++) {
                    direction.zero().setComponent(side/2,(side&1)==0 ? 1 : -1);
                    normal.transform(direction).normalize();
                    int v = ModelLight.pack(lights[i],direction.x,direction.y,direction.z,false);
                    if (v!=bytes.getInt(base+52+4*side)) throw new AssertionError("Instance lighting at " + i);
                    if (side==3) result=result*31+v;
                }
            }
            expected=result;
        }

        @Override public long execute() {
            bytes.clear();
            for (int i=0; i<transforms.length; i++) writer.write(bytes,transforms[i],colors[i],lights[i],false);
            long check = 1;
            for (int i=64; i<bytes.position(); i+=76) check=check*31+bytes.getInt(i);
            return check;
        }

        @Override public void validate(long result) {
            if (result!=expected) throw new AssertionError("Instance lighting checksum");
        }
    }
}

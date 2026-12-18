package com.haikalat.host.renderer.terrain.sort;

import com.haikalat.host.renderer.scene.QuadPermutation;

import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import java.nio.IntBuffer;
import static java.lang.Float.intBitsToFloat;

/** Distances are transient. Keep only centers and the index permutation with the mesh. */
public final class TranslucentOrder {
    private final float[] centers;
    private final int[] order;
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);
    private static final class Scratch {
        final QuadPermutation sorter = new QuadPermutation();
        float[] distances = new float[256];
    }
    private boolean valid;
    private float eyeX, eyeY, eyeZ;

    public TranslucentOrder(int[] words) {
        int count = words.length / (4 * SectionMesh.WORDS);
        order = new int[count];
        centers = new float[count*3];
        for (int i = 0; i < count; i++) {
            int p = 4 * SectionMesh.WORDS * i;
            for (int j = 0; j < 3; j++) centers[i*3+j] =
                    (intBitsToFloat(words[p+j])+intBitsToFloat(words[p+2*SectionMesh.WORDS+j]))*.5f;
        }
    }

    /**
     * The coordinates are relative to this mesh. A visibility rebuild or a turn on the spot
     * does not invalidate its order. Within one camera section only the three aligned
     * section planes need updates, just as for the game's transparency trigger.
     */
    public boolean moved(float x, float y, float z) {
        if (!valid) return true;
        float dx=x-eyeX, dy=y-eyeY, dz=z-eyeZ;
        if (dx*dx+dy*dy+dz*dz<=1f) return false;
        int cx=cell(x), cy=cell(y), cz=cell(z);
        return cx==0 || cy==0 || cz==0 || cx!=cell(eyeX) || cy!=cell(eyeY) || cz!=cell(eyeZ);
    }

    private static int cell(float value) { return (int)Math.floor(value)>>4; }

    public boolean update(float x, float y, float z) {
        eyeX=x;
        eyeY=y;
        eyeZ=z;
        Scratch scratch = SCRATCH.get();
        if (scratch.distances.length < order.length) scratch.distances = new float[order.length];
        for (int i = 0; i < order.length; i++) {
            float dx = centers[3*i]-x, dy = centers[3*i+1]-y, dz = centers[3*i+2]-z;
            scratch.distances[i] = dx*dx + dy*dy + dz*dz;
        }
        if (valid && QuadPermutation.stillOrdered(scratch.distances,order)) return false;
        scratch.sorter.sort(scratch.distances, order);
        valid = true;
        return true;
    }

    public void write(IntBuffer dest) {
        if (!valid) throw new IllegalStateException("Order has not been computed");
        for (int index : order) quad(dest,index*4);
    }

    public static void quad(IntBuffer dest, int v) {
        dest.put(v).put(v+1).put(v+2).put(v+2).put(v+3).put(v);
    }
}

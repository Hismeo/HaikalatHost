package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Completed CPU layers can travel directly from mesh workers to the render thread.
 * Only the render thread returns published storage. A worker never waits for it.
 * Allow a full worker window in a busy layer. Idle layers do not reserve their share
 * of the global cache (4 MiB per worker, capped at 32 MiB across all fixed layers).
 * Core's staging pool owns direct buffers. These are heap arrays upstream of GPU staging.
 */
public final class MeshExchange {
    private static final int MIN_WORDS = 1024, MAX_WORDS = 131072;
    private final Pool[] spare = new Pool[Layer.COUNT];
    private final int limit;
    private final AtomicInteger words = new AtomicInteger();

    public MeshExchange(int workers) {
        if (workers < 1) throw new IllegalArgumentException("No mesh workers");
        // Four CPU jobs and two finished results per worker can return together.
        int slots = Math.min(workers, 8) * 6;
        limit = Math.min(workers, 8) * (1<<20);
        for (int i = 0; i < spare.length; i++) {
            if (i != Layer.TRANSLUCENT.ordinal()) spare[i] = new Pool(slots);
        }
    }

    /** A layer holds at most 48 references. Keep them ordered by capacity, FIFO on
     * ties. Only references move under the lock. Vertex copies stay on workers. */
    private static final class Pool {
        private final int[][] buffers;
        private int size;

        Pool(int slots) { buffers = new int[slots][]; }

        synchronized boolean offer(int[] data) {
            if (size == buffers.length) return false;
            int i = size;
            while (i > 0 && buffers[i-1].length > data.length) i--;
            System.arraycopy(buffers,i,buffers,i+1,size-i);
            buffers[i] = data;
            size++;
            return true;
        }

        synchronized int[] take(int preferred, boolean allowSmaller) {
            if (size == 0) return null;
            int max = buffers[size-1].length;
            if (!allowSmaller && preferred > max) return null;
            int capacity = Math.min(preferred,max);
            int lo = 0, hi = size-1;
            while (lo < hi) {
                int mid = (lo+hi) >>> 1;
                if (buffers[mid].length < capacity) lo = mid+1;
                else hi = mid;
            }
            int[] result = buffers[lo];
            size--;
            System.arraycopy(buffers,lo+1,buffers,lo,size-lo);
            buffers[size] = null;
            return result;
        }
    }

    /** Small layers are cheaper to copy. Sorted and compact layers have different storage contracts. */
    boolean transferable(int layer, int used, int capacity) {
        return spare[layer] != null && used >= MIN_WORDS && capacity <= MAX_WORDS;
    }

    /** First write of the next nonempty layer, not the previous mesh's completion.
     * This gives uploads time to return a buffer and leaves empty layers allocation-free. */
    int[] acquire(int layer, int previousCapacity) {
        var recycled = spare[layer].take(previousCapacity,true);
        if (recycled == null) return new int[Math.clamp(previousCapacity,MIN_WORDS,MAX_WORDS)];
        words.addAndGet(-recycled.length);
        return recycled;
    }

    /** When an estimate was low, an upload may already have returned a suitable
     * larger array. Reuse it before allocating. Never copy an uninitialized suffix. */
    int[] grow(int layer, int[] data, int used) {
        int capacity = data.length * 2;
        var pool = spare[layer];
        if (pool != null && capacity <= MAX_WORDS) {
            var larger = pool.take(capacity,false);
            if (larger != null) {
                words.addAndGet(-larger.length);
                System.arraycopy(data,0,larger,0,used);
                recycle(pool,data);
                return larger;
            }
        }
        return Arrays.copyOf(data,capacity);
    }

    private void recycle(Pool pool, int[] data) {
        // Reserve before publishing. A worker may take ownership immediately.
        if (words.addAndGet(data.length)>limit || !pool.offer(data)) words.addAndGet(-data.length);
    }

    int cachedBytes() { return words.get()*Integer.BYTES; }

    boolean shouldTrim(int layer,int used,int capacity) {
        return spare[layer]!=null && capacity>MAX_WORDS && used<=MAX_WORDS;
    }

    /** End ownership after upload or rejection. Compact position tails are never scratch space. */
    public long release(SectionMesh mesh) {
        if (mesh == null) return 0;
        long bytes = mesh.partition() == null ? 0 : release(mesh.partition().interior());
        if (mesh.drawCounts() == null) return bytes;
        for (int i=0; i<Layer.COUNT; i++) {
            if (mesh.compact(i) || mesh.drawCounts()[i] == 0) continue;
            int[] data = mesh.layers()[i];
            if (data.length == 0) continue;
            bytes += (long)mesh.drawCounts()[i] * 4 * SectionMesh.WORDS * Integer.BYTES;
            mesh.layers()[i] = SectionMesh.NO_VERTICES;
            recycle(spare[i],data);
        }
        return bytes;
    }
}

package com.haikalat.host.renderer.terrain.upload;

import com.haikalat.host.renderer.diagnostics.Counters;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.backend.sync.GpuFence;
import com.kaleblangley.haikalat.gpu.memory.FrameRingLayout;
import com.kaleblangley.haikalat.gpu.sync.SlotCompletionTracker;
import java.nio.IntBuffer;
import static org.lwjgl.opengl.GL46C.glCopyNamedBufferSubData;

/** A small coherent upload ring, separate from the much larger GPU-resident
 * terrain pages. Workers' arrays copy straight into the next available slot.
 * One fence covers this batch's transfers, not the subsequent world draws. */
final class TerrainTransfer implements AutoCloseable {
    private static final int BYTES=4<<20;
    private static final int WORDS=BYTES/Integer.BYTES;
    private final FrameRingLayout layout=new FrameRingLayout(BYTES,2,256);
    private final SlotCompletionTracker<GpuFence> fences;
    private final GlBuffer staging=GlBuffer.dynamicVertexBuffer();
    private final IntBuffer[] windows=new IntBuffer[2];
    private final Counters counters;
    private int next,slot=-1,cursor;
    private boolean busy,failed,closed;

    TerrainTransfer(Counters counters) {
        this.counters=counters;
        fences=new SlotCompletionTracker<>(2,GpuFence::insert,
                (f,t)->t==0 ? f.isSignaled() : f.waitFor(t),this::completed);
        try {
            staging.allocatePersistentCoherentWrite(layout.storageBytes());
            var mapping=staging.mapPersistentCoherentWrite();
            if (mapping==null) throw new IllegalStateException("Could not map terrain upload slots");
            var words=mapping.asIntBuffer();
            for (int i=0;i<windows.length;i++)
                windows[i]=words.slice(Math.toIntExact(layout.slotOffsetBytes(i)/Integer.BYTES),WORDS);
        } catch (RuntimeException | Error failure) {
            staging.close();
            throw failure;
        }
    }

    private void completed(GpuFence fence) {
        fence.close();
        counters.transferComplete++;
    }

    /** An abandoned range is safe to write again, since only submit advances cursor. */
    IntBuffer acquire(int words) {
        if (closed || failed) throw new IllegalStateException("Unavailable terrain upload slots");
        if (busy || words>WORDS-cursor) return null;
        if (slot<0) {
            if (fences.awaitReusable(next,0)) slot=next;
            else if (fences.awaitReusable(next^1,0)) slot=next^1;
            else {
                busy=true;
                counters.transferBusy++;
                return null;
            }
        }
        return windows[slot].position(cursor);
    }

    void submit(GlBuffer destination,long offset) {
        IntBuffer source=windows[slot];
        long bytes=(long)(source.position()-cursor)*Integer.BYTES;
        if (bytes<=0 || offset<0 || offset>destination.sizeBytes()-bytes)
            throw new IllegalArgumentException("Invalid terrain transfer range");
        long from=layout.slotOffsetBytes(slot)+(long)cursor*Integer.BYTES;
        // Core copyTo only copies a prefix. Both ends here are sub-allocations.
        cursor=source.position();
        glCopyNamedBufferSubData(staging.id(),destination.id(),from,offset,bytes);
        counters.transferCopies++;
        counters.transferBytes+=bytes;
        counters.transferPeak=Math.max(counters.transferPeak,(long)cursor*Integer.BYTES);
    }

    void finish() {
        busy=false;
        if (slot<0) return;
        int used=slot;
        slot=-1;
        if (cursor==0) return;
        cursor=0;
        // A failed insertion makes both slots unavailable until the resource is torn down.
        failed=true;
        fences.capture(used);
        counters.transferIssued++;
        next=used^1;
        failed=false;
    }

    @Override public void close() {
        if (closed) return;
        closed=true;
        try {
            finish();
            for (int i=0;i<2;i++) {
                if (!fences.awaitReusable(i,2_000_000_000L))
                    throw new IllegalStateException("Timed out draining terrain upload slot "+i);
            }
            staging.unmap();
        } finally {
            fences.discard(0);
            fences.discard(1);
            staging.close();
        }
    }
}

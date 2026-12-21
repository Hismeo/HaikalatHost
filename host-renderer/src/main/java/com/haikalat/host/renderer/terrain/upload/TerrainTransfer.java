package com.haikalat.host.renderer.terrain.upload;

import com.haikalat.host.renderer.diagnostics.Counters;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.backend.sync.GpuFence;
import com.kaleblangley.haikalat.gpu.memory.FrameRingLayout;
import com.kaleblangley.haikalat.gpu.sync.SlotCompletionTracker;
import java.nio.IntBuffer;
import java.util.function.Supplier;
import static com.haikalat.host.renderer.terrain.lifecycle.TerrainFailures.*;
import static org.lwjgl.opengl.GL46C.glCopyNamedBufferSubData;

/** A small coherent upload ring, separate from the much larger GPU-resident
 * terrain pages. Workers' arrays copy straight into the next available slot.
 * Batches append to disjoint ranges. Fence a slot before rewinding it. */
final class TerrainTransfer implements AutoCloseable {
    private static final int BYTES=4<<20;
    private static final int WORDS=BYTES/Integer.BYTES;
    private final FrameRingLayout layout=new FrameRingLayout(BYTES,2,256);
    private final SlotCompletionTracker<GpuFence> fences;
    private final GlBuffer staging=GlBuffer.dynamicVertexBuffer();
    private GlBuffer overflow;
    private final IntBuffer[] windows=new IntBuffer[2];
    private final Counters counters;
    private int next,slot=-1,cursor;
    private boolean busy,failed,closed;

    TerrainTransfer(Counters counters) {
        this(counters,GpuFence::insert);
    }

    TerrainTransfer(Counters counters,Supplier<GpuFence> insert) {
        this.counters=counters;
        fences=new SlotCompletionTracker<>(2,insert,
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
        long from=layout.slotOffsetBytes(slot)+(long)cursor*Integer.BYTES;
        // A throwing submission may already have reached the driver.
        cursor=source.position();
        // Core copyTo only copies a prefix. Both ends here are sub-allocations.
        copy(staging,from,destination,offset,bytes);
        counters.transferCopies++;
        counters.transferBytes+=bytes;
        counters.transferPeak=Math.max(counters.transferPeak,(long)cursor*Integer.BYTES);
    }

    /** Both slots can still be read by earlier copies. Replace the storage of a small
     * source buffer, never a live terrain page. GL keeps the old source alive for the copy. */
    void spill(IntBuffer source, GlBuffer destination, long offset) {
        if (closed || failed) throw new IllegalStateException("Unavailable terrain upload slots");
        // The current range did not fit. Let the next reservation try the other slot.
        if (slot >= 0) finish();
        if (overflow==null) overflow=GlBuffer.dynamicVertexBuffer();
        overflow.upload(source);
        copy(overflow,0,destination,offset,overflow.sizeBytes());
        counters.transferFallbackBytes+=overflow.sizeBytes();
    }

    static void copy(GlBuffer source,long from,GlBuffer destination,long offset,long bytes) {
        if (bytes<=0 || from<0 || from>source.sizeBytes()-bytes || offset<0 || offset>destination.sizeBytes()-bytes)
            throw new IllegalArgumentException("Invalid terrain transfer range");
        glCopyNamedBufferSubData(source.id(),destination.id(),from,offset,bytes);
    }

    /** The smallest upload budget is 1 MiB. Keep that much room for another batch.
     * All writes before cursor have already been submitted and remain untouchable. */
    void endBatch() {
        busy = false;
        if (WORDS - cursor < (1 << 20) / Integer.BYTES) finish();
    }

    void finish() {
        busy=false;
        if (slot<0) return;
        if (cursor!=0) {
            // Core cannot record an unsuccessful insertion. Keep ownership until
            // a later finish in this context actually captures the submitted work.
            failed=true;
            fences.capture(slot);
            counters.transferIssued++;
            next=slot^1;
            failed=false;
            cursor=0;
        }
        slot=-1;
    }

    @Override public void close() {
        if (closed) return;
        closed=true;
        Throwable failure=attempt(null,this::finish);
        for (int i=0;i<2;i++) {
            try {
                if (!fences.awaitReusable(i,2_000_000_000L))
                    throw new IllegalStateException("Timed out draining terrain upload slot "+i);
            } catch (RuntimeException | Error error) {
                failure=append(failure,error);
            }
        }
        if (failure==null) failure=attempt(null,()->{
            if (!staging.unmap()) throw new IllegalStateException("Invalid terrain upload mapping");
        });
        failure=attempt(failure,()->fences.discard(0));
        failure=attempt(failure,()->fences.discard(1));
        if (overflow!=null) failure=attempt(failure,overflow::close);
        rethrow(attempt(failure,staging::close));
    }
}

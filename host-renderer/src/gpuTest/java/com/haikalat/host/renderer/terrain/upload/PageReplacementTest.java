package com.haikalat.host.renderer.terrain.upload;

import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.resource.mesh.QuadIndices;
import static org.lwjgl.opengl.GL46C.*;

public final class PageReplacementTest {
    private static void checkCopies() {
        var counters=new Counters();
        try (var target=com.kaleblangley.haikalat.backend.buffer.GlBuffer.staticVertexBuffer();
             var transfer=new TerrainTransfer(counters)) {
            target.allocateDynamicStorage(32);
            for (int i=0;i<2;i++) {
                transfer.acquire(2).put(i).put(~i);
                transfer.submit(target,8L*i+16);
                transfer.acquire(2).put(i+9).put(i-2);
                transfer.submit(target,8L*i);
                if (transfer.acquire(1<<20)!=null) throw new AssertionError("Would cross a slot boundary");
                transfer.finish();
            }
            int[] result=new int[8];
            glGetNamedBufferSubData(target.id(),0L,result);
            if (!java.util.Arrays.equals(result,new int[]{9,-2,10,-1,0,-1,1,-2}))
                throw new AssertionError("Overlapping terrain transfer offsets");
            var scratch=org.lwjgl.BufferUtils.createIntBuffer(4);
            scratch.put(0).put(10).put(11).put(0).flip().position(1).limit(3);
            transfer.spill(scratch,target,8);
            scratch.clear().put(1).put(-2).flip();
            transfer.spill(scratch,target,24);
            glGetNamedBufferSubData(target.id(),0L,result);
            if (counters.transferFallbackBytes!=16 || !java.util.Arrays.equals(result,new int[]{9,-2,10,11,0,-1,1,-2}))
                throw new AssertionError("Orphaned upload did not preserve offsets or earlier copies");
        }
        if (counters.transferIssued!=2 || counters.transferComplete!=2 || counters.transferBytes!=32)
            throw new AssertionError("Undrained terrain copy");
    }

    private static void checkTransferBatches() {
        var counters = new Counters();
        int bytes = 3 << 20;
        try (var target = com.kaleblangley.haikalat.backend.buffer.GlBuffer.staticVertexBuffer();
             var transfer = new TerrainTransfer(counters)) {
            target.allocateDynamicStorage(bytes + 16);
            for (int i = 0; i < 2; i++) {
                var range = transfer.acquire(2);
                if (range.position() != 2*i) throw new AssertionError("Rewound an active upload slot");
                range.put(i + 5).put(~i);
                transfer.submit(target,8L*i);
                transfer.endBatch();
            }
            if (counters.transferIssued != 0) throw new AssertionError("Fenced two small batches");
            var large = transfer.acquire(bytes / 4);
            for (int i = 0; i < bytes / 4; i++) large.put(i);
            transfer.submit(target,16);
            transfer.endBatch();
            if (counters.transferIssued != 1) throw new AssertionError("Unfenced full slot");
            var next = transfer.acquire(1);
            if (next == null || next.position() != 0) throw new AssertionError("Did not switch slots");
            next.put(42);
            transfer.submit(target,16);
            transfer.endBatch();
            int[] result = new int[6];
            glGetNamedBufferSubData(target.id(),0L,result);
            if (!java.util.Arrays.equals(result,new int[]{5,-1,6,-2,42,1}))
                throw new AssertionError("Batched copies changed order or overlapped");
        }
        if (counters.transferIssued != 2 || counters.transferComplete != 2)
            throw new AssertionError("Last partial slot was not drained");
    }

    /** Simulate a full first page without allocating or uploading a giant CPU mesh. */
    public static void run() {
        checkCopies();
        checkTransferBatches();
        var stats = new Counters();
        try (var indices=new QuadIndices(); var stream=new PageStream(stats,indices,false)) {
            int[] data=new int[4*7];
            var first=stream.reserve(1,null);
            stream.append(data);
            var space=first.page().space;
            var filler=space.tryAllocate(space.snapshot().capacity()-1);
            if (filler==null) throw new AssertionError("Failed to occupy the rest of the page");

            var moved=stream.reserve(1,first);
            stream.append(data);
            if (moved.page()==first.page()) throw new AssertionError("Overwrote a live range");
            filler.close();
            first.release();

            var replaced=stream.reserve(1,moved);
            stream.append(data);
            stream.flush();
            if (replaced.page()!=moved.page() || replaced.firstVertex()==moved.firstVertex())
                throw new AssertionError("Replacement changed groups or reused an in-flight vertex range");
            if (stats.pageMigrations!=1 || stats.vertexWrites!=2) throw new AssertionError("Redundant transfers");
            moved.release();
            replaced.release();
            stream.collect();
            if (stream.occupancy().live()!=0 || glGetError()!=GL_NO_ERROR) throw new AssertionError("Leaked terrain range");
        }
        try (var indices=new QuadIndices(); var stream=new PageStream(stats,indices,false)) {
            var first=stream.reserve(128,null);
            stream.append(new int[128*28]);
            int capacity=first.page().space.capacity();
            int remaining=capacity-(capacity>>>7)-128;
            var fill=stream.reserve(remaining,null);
            stream.append(new int[remaining*28]);
            var next=stream.reserve(1,null);
            stream.append(new int[28]);
            var edited=stream.reserve(129,first);
            stream.append(new int[129*28]);
            stream.flush();
            if (first.page()!=fill.page() || first.page()==next.page() || first.page()!=edited.page()
                    || stream.occupancy().live()!=remaining+128+1+129 || stats.pageMigrations!=1)
                throw new AssertionError("Fresh uploads consumed the room for concurrent replacements");
            next.release();
            fill.release();
            first.release();
            edited.release();
            stream.collect();
            if (stream.occupancy().live()!=0 || stream.occupancy().reserved()!=capacity)
                throw new AssertionError("Failed to reclaim replacement headroom");
        }
        System.out.println("PASS replacement stayed on its current page after an earlier page became free");
    }
}

package com.haikalat.host.renderer.terrain.upload;

import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.resource.mesh.QuadIndices;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.kaleblangley.haikalat.backend.sync.GpuFence;
import static org.lwjgl.opengl.GL46C.*;

public final class PageReplacementTest {
    private static final int WATER = Layer.TRANSLUCENT.ordinal();
    private static final int QUAD = SectionMesh.WORDS*4;

    private static void checkFailedTransfer() {
        var stats = new Counters();
        var injected = new IllegalStateException("First capture failed");
        int[] attempts = {0};
        try (var target = com.kaleblangley.haikalat.backend.buffer.GlBuffer.staticVertexBuffer();
             var transfer = new TerrainTransfer(stats,()->{
                 if (attempts[0]++ == 0) throw injected;
                 return GpuFence.insert();
             })) {
            target.allocateDynamicStorage(16);
            transfer.acquire(1).put(41);
            transfer.submit(target,0);
            try {
                transfer.finish();
                throw new AssertionError("Expected capture failure");
            } catch (IllegalStateException error) {
                if (error!=injected) throw error;
            }
            try {
                transfer.acquire(1);
                throw new AssertionError("Reused a slot without a fence");
            } catch (IllegalStateException expected) {
                // No token was recorded. A second finish must cover the earlier copy.
            }
            transfer.finish();
            transfer.acquire(1).put(42);
            transfer.submit(target,4);
            int[] result = new int[2];
            glGetNamedBufferSubData(target.id(),0,result);
            if (result[0]!=41 || result[1]!=42) throw new AssertionError("Overwrote in-flight data");
        }
        if (attempts[0]!=3 || stats.transferIssued!=2 || stats.transferComplete!=2)
            throw new AssertionError("Lost upload completion after failed capture");
    }

    private static SectionMesh water(int... positions) {
        int[][] layers = SectionMesh.EMPTY.layers().clone();
        layers[WATER]=new int[positions.length*QUAD];
        for (int i=0; i<positions.length; i++) for (int v=0; v<4; v++)
            layers[WATER][i*QUAD+v*SectionMesh.WORDS]=Float.floatToRawIntBits(positions[i]);
        return new SectionMesh(layers,SectionMesh.OPEN,SectionMesh.NO_ENTITIES,SectionMesh.NO_ENTITIES,
                layers[WATER].length*4);
    }

    private static SectionMesh split(SectionMesh interior,SectionMesh edge) {
        return new SectionMesh(edge.layers(),edge.connectivity(),edge.local(),edge.global(),
                edge.bytes()+(interior==null ? 0 : interior.bytes()),0,null,edge.drawCounts(),
                new SectionMesh.Partition(interior,new int[]{1}));
    }

    private static void verifyWater(TerrainArena.Slice slice,int... expected) {
        var draw=slice.primary(WATER);
        var page=draw.page(WATER);
        int[] indices=new int[draw.count[WATER]], word=new int[1];
        glGetNamedBufferSubData(page.indices.id(),4L*draw.first(WATER),indices);
        if (indices.length!=expected.length*6) throw new AssertionError("Wrong number of indices");
        for (int i=0;i<expected.length;i++) {
            long vertex=draw.base[WATER]+indices[6*i];
            glGetNamedBufferSubData(page.vertices.id(),vertex*SectionMesh.WORDS*4,word);
            if (Float.intBitsToFloat(word[0])!=expected[i]) throw new AssertionError("Wrong vertex at "+i);
        }
    }

    private static void checkWaterMigration() {
        var stats=new Counters();
        var injected=new IllegalStateException("First retirement failed");
        int[] attempts={0};
        try (var arena=new TerrainArena(stats,false,false,()->{
            if (attempts[0]++==0) throw injected;
            return GpuFence.insert();
        })) {
            var original=arena.upload(split(water(1,4),SectionMesh.EMPTY),null,-10,0,0);
            var page=original.page(WATER);
            // Exhaust indices only, before flushing the original vertices. A migration
            // must flush the source first, and position the copied range after the edge.
            try (var filler=page.indexSpace.tryAllocate(page.indexSpace.capacity()-2)) {
                if (filler==null) throw new AssertionError("Unexpected index reservation");
                var edge=arena.upload(split(null,water(2)),original,-10,0,0);
                var empty=arena.upload(split(null,SectionMesh.EMPTY),original,10,0,0);
                arena.flush();
                if (edge.page(WATER)==page || empty.page(WATER)==page || arena.storage().vertexLive()!=7L*QUAD*4
                        || stats.vertexUploads!=3L*QUAD*4 || arena.storage().indexLive()!=7L*24)
                    throw new AssertionError("Wrong water copy or occupancy");
                verifyWater(original,4,1);
                verifyWater(edge,4,2,1);
                verifyWater(empty,1,4);

                // Fail the CPU append after another cross-page GPU copy has been issued.
                var bad=water(3);
                int[] counts=new int[Layer.COUNT];
                counts[Layer.SOLID.ordinal()]=2;
                bad.layers()[Layer.SOLID.ordinal()]=new int[QUAD];
                bad=new SectionMesh(bad.layers(),bad.connectivity(),bad.local(),bad.global(),bad.bytes()+QUAD*8,
                        0,null,counts);
                try {
                    arena.upload(split(null,bad),original,0,0,0);
                    throw new AssertionError("Expected short vertex array");
                } catch (IndexOutOfBoundsException expected) {
                    arena.discardPending();
                }
                long held=12L*QUAD*4;
                if (arena.storage().vertexLive()!=held) throw new AssertionError("Reused a submitted range");
                try {
                    arena.collect();
                    throw new AssertionError("Expected retirement failure");
                } catch (IllegalStateException error) {
                    if (error!=injected) throw error;
                }
                if (arena.pending()!=1 || arena.storage().vertexLive()!=held)
                    throw new AssertionError("Failed capture lost ownership");
                arena.collect();
                glFinish();
                arena.collect();
                if (arena.pending()!=0 || arena.storage().vertexLive()!=7L*QUAD*4)
                    throw new AssertionError("Retirement retry missed a range");
                verifyWater(original,4,1);
                verifyWater(edge,4,2,1);
                verifyWater(empty,1,4);
                arena.retire(edge);
                arena.retire(original);
                arena.retire(empty);
            }
            arena.collect();
            glFinish();
            arena.collect();
            if (arena.storage().vertexLive()!=0 || page.liveIndexQuads!=0 || stats.fenceComplete!=2
                    || stats.fenceIssued!=2 || glGetError()!=GL_NO_ERROR) throw new AssertionError("Water retirement");
        }
    }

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
        checkFailedTransfer();
        checkWaterMigration();
        System.out.println("PASS water page migration, aborted upload ranges and failed fence capture recovery");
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

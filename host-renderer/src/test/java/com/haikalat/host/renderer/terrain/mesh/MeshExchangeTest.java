package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.SectionInput.VertexSink;
import com.haikalat.host.renderer.terrain.Inputs;
import java.util.Arrays;
import java.util.ArrayDeque;
import java.util.Random;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

class MeshExchangeTest {
    private static SectionMesh build(SectionBuilder builder, int faces, int tag) {
        return builder.build(new Inputs.Empty() {
            @Override public void extras(VertexSink out) {
                for (var layer:Layer.values()) {
                    for (int i=0; i<faces*4; i++)
                        out.vertex(layer,i&15,(i>>4)&15,1,tag+layer.ordinal(),0,1,0x00f000f0);
                }
            }
        },0,0,0,()->false);
    }

    @Test @Timeout(30)
    void concurrentBuildersNeverObserveAnArrayStillWaitingForUpload() throws Exception {
        record Ready(int tag, SectionMesh mesh) {}
        var exchange = new MeshExchange(4);
        var local = ThreadLocal.withInitial(() -> new SectionBuilder(false,false,exchange));
        try (var pool = Executors.newFixedThreadPool(4)) {
            var complete = new ExecutorCompletionService<Ready>(pool);
            int submitted = 0;
            for (int uploaded = 0; uploaded < 160; uploaded++) {
                while (submitted < 160 && submitted - uploaded < 16) {
                    int tag = submitted++ * Layer.COUNT;
                    complete.submit(() -> new Ready(tag,build(local.get(),64+tag%400,tag)));
                }
                var ready = complete.take().get();
                checkAndRelease(exchange,ready.mesh(),ready.tag());
            }
        }
    }

    private static void checkAndRelease(MeshExchange exchange, SectionMesh mesh, int tag) {
        for (int i=0; i<Layer.COUNT; i++) {
            assertEquals(64+tag%400,mesh.quads(i));
            for (int j=0; j<mesh.quads(i)*4; j++)
                assertEquals(tag+i,mesh.layers()[i][j*SectionMesh.WORDS+3]);
        }
        assertTrue(exchange.release(mesh)>0);
        assertEquals(0,exchange.release(mesh));
    }

    @Test void unfinishedArraysCannotBeReusedAndOnlyTheValidPrefixTravels() {
        var exchange = new MeshExchange(2);
        var builders = new SectionBuilder[] {
                new SectionBuilder(false,true,exchange), new SectionBuilder(false,true,exchange) };
        var pending = new ArrayDeque<SectionMesh>();
        var random = new Random(6307);
        int reused = 0;
        var returned = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<int[],Boolean>());
        for (int i=0; i<110; i++) {
            if (i<100) {
                int faces=40+random.nextInt(2048);
                var mesh=build(builders[i%2],faces,i);
                if (returned.contains(mesh.layers()[0])) reused++;
                pending.add(mesh);
            }
            if (pending.size()<=10 && i<100) continue;
            var mesh=pending.remove();
            int tag=i-10, count=mesh.quads(0);
            var exact=build(new SectionBuilder(),count,tag);
            assertEquals(exact.bytes(),mesh.bytes());
            for (int layer=0; layer<Layer.COUNT; layer++) {
                assertEquals(count,mesh.reservedQuads(layer));
                assertEquals(count,mesh.quads(layer));
                assertArrayEquals(exact.layers()[layer],Arrays.copyOf(mesh.layers()[layer],count*28));
            }
            returned.add(mesh.layers()[0]);
            assertEquals(4L*count*28*4,exchange.release(mesh));
            assertEquals(0,exchange.release(mesh));
            assertEquals(count*28,mesh.layers()[Layer.TRANSLUCENT.ordinal()].length);
        }
        assertTrue(reused>60);
        assertTrue(pending.isEmpty());
    }

    @Test void allLayersShareOneBoundedBudgetAndPollingReturnsSpace() {
        var exchange = new MeshExchange(1);
        var builder = new SectionBuilder(false,false,exchange);
        var waiting = new ArrayDeque<SectionMesh>();
        for (int i=0;i<4;i++) waiting.add(build(builder,3200,i));
        for (var mesh:waiting) exchange.release(mesh);
        assertEquals(4*1024*1024,exchange.cachedBytes());
        for (int i=0;i<2;i++) {
            for (var layer:Layer.values()) {
                if (layer==Layer.TRANSLUCENT) continue;
                assertEquals(131072,exchange.acquire(layer.ordinal(),1024).length);
            }
        }
        assertEquals(0,exchange.cachedBytes());
        assertEquals(1024,exchange.acquire(0,1024).length);
        assertEquals(0,exchange.cachedBytes());
    }

    @Test void aWorkerCanGrowIntoALargerReturnedBufferWithoutLosingTheWrittenPrefix() {
        var exchange = new MeshExchange(1);
        var builder = new SectionBuilder(false,false,exchange);
        var small = build(builder,64,1);
        var large = build(builder,320,2);
        var first = small.layers()[0];
        var second = large.layers()[0];
        exchange.release(large);
        exchange.release(small);
        assertSame(first,exchange.acquire(0,first.length));
        int cached = exchange.cachedBytes();
        Arrays.fill(second,-7);
        var grown = exchange.grow(0,first,64*28);
        assertSame(second,grown);
        assertArrayEquals(Arrays.copyOf(first,64*28),Arrays.copyOf(grown,64*28));
        assertEquals(-7,grown[64*28]);
        assertEquals(cached-4*(second.length-first.length),exchange.cachedBytes());
        assertSame(first,exchange.acquire(0,first.length));
    }

    @Test void oneLayerCanOccupyTheEntirePendingWindow() {
        var exchange = new MeshExchange(1);
        var builder = new SectionBuilder(false,false,exchange);
        var waiting = new ArrayDeque<SectionMesh>();
        for (int i=0;i<6;i++) waiting.add(build(builder,150,i));
        var solid = waiting.stream().map(m -> m.layers()[0]).toList();
        for (var mesh:waiting) exchange.release(mesh);
        for (var expected:solid) assertSame(expected,exchange.acquire(0,1024));
    }

    @Test void arraysReleasedBetweenJobsAreReusedByTheVeryNextBuild() {
        var exchange = new MeshExchange(1);
        var builder = new SectionBuilder(false,false,exchange);
        var mesh=build(builder,240,1);
        var vertices=mesh.layers()[0];
        exchange.release(mesh);
        assertSame(vertices,build(builder,140,2).layers()[0]);
        var oversized=build(builder,5000,3);
        assertEquals(0,exchange.release(oversized));
        // A normal job retires the oversized scratch. The next job can use the pool again.
        exchange.release(build(builder,80,4));
        assertTrue(exchange.release(build(builder,80,5))>0);
    }

    @Test void compactTinyOversizedAndCancelledBuildsRemainIndependent() {
        var exchange = new MeshExchange(1);
        var raw = new SectionBuilder(false,false,exchange);
        assertEquals(0,exchange.release(build(raw,32,0)));
        assertEquals(0,exchange.release(build(raw,5000,0)));
        assertNull(raw.build(new Inputs.Empty(),0,0,0,()->true));
        var compact = build(new SectionBuilder(true,true,exchange),64,88);
        assertTrue(compact.compact(0));
        assertEquals(0,exchange.release(compact));
        assertEquals(64,compact.quads(0));
    }
}

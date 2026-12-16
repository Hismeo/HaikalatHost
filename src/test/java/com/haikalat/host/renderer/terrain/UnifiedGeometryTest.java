package com.haikalat.host.renderer.terrain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** No GL context. Real Core allocations, individual block offsets, and delayed completion callbacks. */
class UnifiedGeometryTest {
    @Test
    void sharesAreBorrowableUntilVisibleDemandAppearsAndReplayKeepsDemand() {
        var budget = new LayerBudget(320, 320, 4);
        assertEquals(10, budget.floor());
        assertTrue(budget.allows(0, 290, true));
        assertFalse(budget.allows(0, 291, false));
        budget.acquire(0, 200);
        budget.observe(1, 120);
        budget.nextFrame();
        assertEquals(120, budget.target(1));
        assertFalse(budget.allows(0, 1, true));
        assertTrue(budget.allows(0, 90, false));
        budget.replay(1);
        budget.nextFrame();
        assertEquals(120, budget.target(1));
        for (int i = 0; i < 48; i++) budget.nextFrame();
        assertEquals(10, budget.target(1));
        budget.observe(0, 200);
        budget.observe(1, 600);
        budget.nextFrame();
        assertTrue(budget.target(1) > budget.target(0));
        int sum = 0;
        for (int i = 0; i < 4; i++) {
            assertTrue(budget.target(i) >= budget.floor());
            sum += budget.target(i);
        }
        assertTrue(sum <= 320);
    }

    @Test
    void growthIsLazyAndLocalOffsetsNeverIdentifyAReservationAlone() throws Exception {
        var sizes = new ArrayList<Integer>();
        var pool = new TerrainRanges(8, 21, 8, 1, (i, size) -> {
            assertEquals(sizes.size() + 1, i);
            sizes.add(size);
            return true;
        });
        var a = virtual(pool, 8);
        var first = a.geometry.slot;
        assertTrue(sizes.isEmpty());
        var b = virtual(pool, 8);
        var c = virtual(pool, 5);
        assertEquals(java.util.List.of(8, 5), sizes);
        assertEquals(3, pool.blockCount());
        assertEquals(0, first.offset());
        assertEquals(0, b.geometry.slot.offset());
        assertEquals(0, c.geometry.slot.offset());
        assertEquals(2, c.geometry.slot.block());
        assertEquals(21, pool.snapshot().allocatedUnits());
        a.geometry.close();
        var release = pool.drain(1);
        assertNull(pool.allocate(geometry(), 8, 0, null));
        release.close();
        var replacement = virtual(pool, 8);
        assertEquals(0, replacement.geometry.slot.block());
        assertFalse(first.use(pool, 0, new TerrainRanges.Visibility()));
        assertTrue(replacement.geometry.virtual());
        assertEquals(3, pool.snapshot().activeAllocationCount());
        pool.materializeAll();
        pool.detachAll();
        assertEquals(0, pool.budget().used());
        assertEquals(29, pool.directRetired());
        assertEquals(0, a.copies);
        assertEquals(1, b.copies);
        assertEquals(1, c.copies);
    }

    @Test
    void explicitAffinityOpensOnFirstUseAndLendsUnusedSpace() {
        var pool = new TerrainRanges(16, 40, 24, 2, (i, n) -> true, TerrainLayer.CUTOUT_MIPPED.ordinal());
        var solid = geometry();
        var mipped = new TerrainGeometry(false, TerrainLayer.CUTOUT_MIPPED, false);
        var view = new TerrainRanges.Visibility();
        assertEquals(0, pool.allocate(solid, 12, 0, view).block());
        assertEquals(1, pool.blockCount());
        assertEquals(1, pool.allocate(mipped, 8, 0, view).block());
        assertEquals(2, pool.blockCount());
        assertEquals(1, pool.allocate(solid, 8, 0, view).block()); // permitted spill
        assertEquals(16, pool.allocate(mipped, 4, 0, view).offset());
        assertEquals(1, pool.budget().floor());
    }

    @Test
    void autoPrefersLargestLayerOnlyOncePhysicalDemandRequiresGrowth() {
        var pool = new TerrainRanges(16, 48, 32, 2, (i, n) -> true, ArenaLayout.ON_GROWTH);
        var mipped = new TerrainGeometry(false, TerrainLayer.CUTOUT_MIPPED, false);
        var view = new TerrainRanges.Visibility();
        assertEquals(0, pool.allocate(mipped, 12, 0, view).block());
        assertEquals(1, pool.blockCount());
        assertEquals(1, pool.allocate(geometry(), 8, 0, view).block());
        assertEquals(1, pool.allocate(mipped, 4, 0, view).block());
        assertEquals(0, pool.allocate(geometry(), 4, 0, view).block());
    }

    @Test
    void relocationRevokesOnlyOldHandlesAndReturnsBothKindsOfCreditAfterCompletion() throws Exception {
        var pool = new TerrainRanges(8, 24, 16, 1, (i, n) -> true, ArenaLayout.RELOCATE);
        var owner = virtual(pool, 4);
        var view = new TerrainRanges.Visibility();
        view.visit(2, false);
        // Supply the result of mesh validation in this CPU-only fixture. ArenaProbe.relocate
        // exercises the full MeshData path with the platform's native LWJGL libraries.
        var prospective = TerrainGeometry.class.getDeclaredField("prospectiveVertices");
        prospective.setAccessible(true);
        prospective.setInt(owner.geometry, 4);
        owner.geometry.finishUpload(17, 0);
        var original = owner.geometry.slot;
        assertTrue(original.use(pool, owner.geometry.revision(), view));
        var extra = virtual(pool, 8);
        long epoch = view.epoch();
        assertThrows(IllegalStateException.class, () -> pool.rebalance((a, b, c, d, n) -> {
            throw new IllegalStateException("copy failed");
        }));
        assertSame(original, owner.geometry.slot);
        assertEquals(8, owner.source);
        assertEquals(epoch, view.epoch());
        pool.drain(2).close();
        owner.failAfterBind = true;
        assertThrows(IllegalStateException.class, () -> pool.rebalance((a, b, c, d, n) -> 9));
        assertSame(original, owner.geometry.slot);
        assertEquals(8, owner.source);
        assertEquals(epoch, view.epoch());
        assertEquals(16, pool.snapshot().allocatedUnits());
        assertEquals(12, pool.directLive());
        pool.drain(2).close();
        assertEquals(12, pool.snapshot().allocatedUnits());
        pool.rebalance((a, b, c, d, n) -> 9);
        assertEquals(9, owner.source);
        assertFalse(original.use(pool, original.revision(), view));
        assertTrue(view.epoch() > epoch);
        assertEquals(1, owner.geometry.slot.block());
        assertEquals(12, pool.budget().used());
        assertEquals(16, pool.snapshot().allocatedUnits());
        assertEquals(12, pool.directLive());
        var fence = pool.drain(3);
        assertEquals(16, pool.snapshot().allocatedUnits());
        fence.close();
        assertEquals(12, pool.snapshot().allocatedUnits());
        assertTrue(pool.directCounters().contains("relocationRetiredBytes=128"));
        owner.geometry.close();
        extra.geometry.close();
        pool.detachAll();
        assertEquals(0, pool.snapshot().allocatedUnits());
    }

    @Test
    void growthFailureDoesNotInvalidateTheOldVaoOrLoopOnTheDriver() {
        int[] calls = {0};
        var pool = new TerrainRanges(8, 16, 8, 1, (i, size) -> { calls[0]++; return false; });
        var a = virtual(pool, 8);
        for (int size = 8; size >= 1; size--) assertNull(pool.allocate(geometry(), size, 0, null));
        assertEquals(1, calls[0]);
        assertEquals(8, pool.capacity());
        assertTrue(a.geometry.virtual());
        assertEquals(0, a.copies);
    }

    @Test
    void recoverableMirrorWinsOverResetUniqueOwnerAndLiveReplaysSurvive() throws Exception {
        var pool = new TerrainRanges(32, 32, 32, 1, null);
        var reset = virtual(pool, 8);
        reset.geometry.resetSection();
        var cold = geometry();
        var hot = geometry();
        var old = new TerrainRanges.Visibility();
        var replay = new TerrainRanges.Visibility();
        old.visit(1, false);
        replay.visit(1, false);
        cold.slot = pool.allocate(cold, 8, 0, old);
        hot.slot = pool.allocate(hot, 16, 0, replay);
        replay.visit(3, true);
        assertNull(pool.allocate(geometry(), 8, 0, replay));
        var release = pool.drain(3);
        assertNotNull(hot.slot);
        assertNull(cold.slot);
        assertEquals(0, reset.copies);
        assertEquals(32, pool.snapshot().allocatedUnits());
        assertEquals(24, pool.budget().used());
        release.close();
        assertEquals(8, pool.snapshot().freeUnits());
        assertEquals(0, replay.epoch());
    }

    @Test
    void neverGroupsNonAdjacentBlocksOrRebasesTheIndirectOffsetOnReplay() {
        var runs = new BlockRuns(8);
        for (int block : new int[]{1, 1, 0, 2, 2, 1, 1, 1}) runs.append(block);
        assertEquals(4, runs.size());
        assertEquals(1, runs.block(0));
        assertEquals(1, runs.block(3));
        assertEquals(2, runs.count(0));
        assertEquals(3, runs.count(3));
        assertEquals(100, runs.offset(3));
        runs.reset();
        runs.append(3);
        assertEquals(1, runs.size());
        assertEquals(1, runs.count(0));
        assertEquals(0, runs.offset(0));
    }

    @Test
    void mixedRandomReleasesDoNotOverlapInFlightRangesOrLeakPolicyCredits() throws Exception {
        var random = new Random(20261216);
        var pool = new TerrainRanges(256, 777, 128, 4, (i, n) -> true);
        var active = new ArrayList<TerrainRanges.Slot>();
        var pending = new ArrayList<AutoCloseable>();
        var occupied = new boolean[6][256];
        var view = new TerrainRanges.Visibility();
        for (int frame = 1; frame <= 200; frame++) {
            view.visit(frame, false);
            for (int i = 0; i < 24; i++) {
                if (!active.isEmpty() && random.nextBoolean()) {
                    var slot = active.remove(random.nextInt(active.size()));
                    slot.retire();
                } else {
                    var g = new TerrainGeometry(false, TerrainLayer.values()[random.nextInt(4)], false);
                    int size = 1 + random.nextInt(72);
                    var slot = pool.allocate(g, size, 0, view);
                    if (slot == null) continue;
                    active.add(slot);
                    g.slot = slot;
                    for (int k = 0; k < size; k++) {
                        assertFalse(occupied[slot.block()][slot.offset() + k]);
                        occupied[slot.block()][slot.offset() + k] = true;
                    }
                }
            }
            // Keep every active mirror pinned. The only retirements in this test are explicit.
            for (var slot : active) assertTrue(slot.use(pool, 0, view));
            var batch = pool.drain(frame);
            if (batch != null) pending.add(batch);
            assertEquals(active.stream().mapToInt(TerrainRanges.Slot::units).sum(), pool.budget().used());
            if (frame % 4 == 0) {
                for (var complete : pending) complete.close();
                pending.clear();
                for (var block : occupied) java.util.Arrays.fill(block, false);
                for (var slot : active) java.util.Arrays.fill(occupied[slot.block()], slot.offset(), slot.offset() + slot.units(), true);
                assertEquals(pool.budget().used(), pool.snapshot().allocatedUnits());
            }
        }
        active.forEach(TerrainRanges.Slot::retire);
        var batch = pool.drain(201);
        if (batch != null) batch.close();
        assertEquals(0, pool.snapshot().allocatedUnits());
        assertEquals(0, pool.budget().used());
    }

    private static TerrainGeometry geometry() { return new TerrainGeometry(false, TerrainLayer.SOLID, false); }

    private static Vao virtual(TerrainRanges pool, int size) {
        var vao = new Vao();
        var slot = pool.allocate(vao.geometry, size, 0, null);
        assertNotNull(slot);
        vao.geometry.bind(slot, 8 + slot.block(), vao);
        return vao;
    }

    static final class Vao implements TerrainGeometry.VertexBinding {
        final TerrainGeometry geometry = geometry();
        int source, copies;
        boolean failAfterBind;
        @Override public void bind(int buffer, long start) {
            source = buffer;
            if (failAfterBind) {
                failAfterBind = false;
                throw new IllegalStateException("Failure after changing the VAO");
            }
        }
        @Override public void materialize(int buffer, long start, int length) {
            assertEquals(source, buffer);
            copies++;
        }
    }
}

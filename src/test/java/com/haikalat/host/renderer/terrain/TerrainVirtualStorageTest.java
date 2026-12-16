package com.haikalat.host.renderer.terrain;

import com.kaleblangley.haikalat.gpu.resource.ResourceRetirementQueue;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

/** Real allocator, replay epochs and Core retirement queue. Only the VAO and fence are simulated. */
class TerrainVirtualStorageTest {
    private static final int BUFFER = 37;
    private final TerrainRanges.Visibility layer = new TerrainRanges.Visibility();

    @Test
    void replacingAnUploadRevokesCachedDrawsButCannotRecycleTheRangeUntilCompletion() {
        var pool = new TerrainRanges(8);
        var geometry = solid();
        var vao = bind(pool, geometry);
        var old = geometry.slot;
        layer.visit(4, false);
        assertTrue(old.use(pool, geometry.revision(), layer));
        layer.visit(5, true);
        long epoch = layer.epoch();

        geometry.beginUpload(null); // revoke before decoding the new mesh
        assertTrue(layer.epoch() > epoch);
        assertSame(old, geometry.slot);
        assertFalse(old.use(pool, old.revision(), layer));
        assertFalse(old.use(pool, geometry.revision(), layer));
        assertTrue(geometry.virtual());
        assertNull(pool.drain(5));

        geometry.bind(pool.allocate(geometry, 4, geometry.revision(), null), BUFFER, vao);
        assertEquals(128, vao.offset);
        assertEquals(0, vao.copies);
        assertEquals(4, pool.directLive());
        assertEquals(4, pool.directPending());
        var fence = new Fence();
        var queue = new ResourceRetirementQueue<AutoCloseable>(() -> fence, () -> {}, () -> fail());
        queue.retire(pool.drain(5), true);
        queue.collect(false);
        assertEquals(0, queue.completedThrough());
        assertNull(pool.allocate(geometry, 4, geometry.revision(), null));
        assertEquals(4, pool.directPending());
        fence.complete = true;
        queue.collect(false);
        assertEquals(1, queue.completedThrough());
        assertTrue(fence.closed);
        assertEquals(4, pool.directRetired());
        assertEquals(0, pool.directPending());
        var other = solid();
        assertEquals(0, bind(pool, other).offset);
        assertFalse(old.use(pool, old.revision(), layer));
        assertTrue(other.virtual());
    }

    @Test
    void pressureEvictsColdMirrorsAndKeepsUnseenVirtualBuffersPinned() throws Exception {
        var pool = new TerrainRanges(12);
        var owner = solid();
        var vao = bind(pool, owner);
        var mirror = solid();
        layer.visit(1, false);
        mirror.slot = pool.allocate(mirror, 8, mirror.revision(), layer);
        assertNull(pool.allocate(solid(), 4, 0, null));
        var release = pool.drain(2);
        assertEquals(1, pool.evictions());
        assertNull(mirror.slot);
        assertTrue(owner.virtual());
        assertFalse(owner.slot.use(new TerrainRanges(4), owner.revision(), layer));
        assertNull(pool.allocate(solid(), 4, 0, null));
        release.close();
        assertEquals(8, pool.snapshot().largestFreeRange());
        assertEquals(0, vao.copies);
        owner.close();
        owner.close();
        assertEquals(0, vao.copies);
        pool.drain(3).close();
        assertEquals(12, pool.snapshot().largestFreeRange());
        assertEquals(0, pool.snapshot().activeAllocationCount());
    }

    @Test
    void failedMaterializationKeepsTheOldVaoPinnedAndTeardownRetriesOnlyLiveOwners() {
        var pool = new TerrainRanges(12);
        var migrated = solid();
        var retry = solid();
        var untouched = solid();
        var first = bind(pool, untouched);
        var second = bind(pool, retry);
        var third = bind(pool, migrated);
        second.failCopy = true;
        assertThrows(IllegalStateException.class, pool::materializeAll);
        assertFalse(migrated.virtual());
        assertTrue(retry.virtual());
        assertTrue(untouched.virtual());
        assertThrows(IllegalStateException.class, pool::detachAll);
        assertEquals(8, pool.directLive());
        assertEquals(4, pool.directPending());
        second.failCopy = false;
        pool.materializeAll();
        pool.detachAll(); // final completion callback
        assertEquals(1, first.copies);
        assertEquals(1, second.copies);
        assertEquals(1, third.copies);
        assertEquals(0, pool.directLive());
        assertEquals(0, pool.directPending());
        assertEquals(12, pool.directRetired());
    }

    @Test
    void resetAndIndependentEboPreserveVanillaStorageWhileExposureIsPermanent() {
        var pool = new TerrainRanges(12);
        var owner = solid();
        var beforeReset = bind(pool, owner);
        owner.resetSection();
        assertEquals(0, beforeReset.copies);
        assertTrue(owner.virtual());
        assertNull(pool.drain(1));
        owner.beginResort(ByteBuffer.allocate(0));
        assertEquals(1, beforeReset.copies);
        assertFalse(owner.virtual());
        var exposed = bind(pool, owner);
        owner.expose();
        owner.expose();
        assertEquals(1, exposed.copies);
        owner.beginUpload(null);
        var next = pool.allocate(owner, 4, owner.revision(), null);
        assertThrows(IllegalStateException.class, () -> owner.bind(next, BUFFER, exposed));
        assertFalse(owner.virtual());
        next.retire();
    }

    @Test
    void pressureRestoresResetVaoBeforeEvictingMirrorsButCloseDoesNotCopy() throws Exception {
        var pool = new TerrainRanges(12);
        var mirror = solid();
        mirror.slot = pool.allocate(mirror, 4, mirror.revision(), layer);
        var owner = solid();
        var vao = bind(pool, owner);
        var closing = solid();
        var closingVao = bind(pool, closing);
        owner.resetSection();
        owner.resetSection();
        closing.resetSection();
        assertNull(pool.allocate(solid(), 4, 0, null));
        var release = pool.drain(1);
        assertEquals(1, vao.copies);
        assertEquals(0, closingVao.copies);
        assertNotNull(mirror.slot);
        assertFalse(owner.virtual());
        assertTrue(closing.virtual());
        assertNull(pool.allocate(solid(), 4, 0, null));
        release.close();
        closing.close();
        pool.drain(2).close();
        assertEquals(0, closingVao.copies);
        assertEquals(8, pool.snapshot().largestFreeRange());
    }

    @Test
    void dedicatedFallbackReleasesOnlyAfterVanillaRebindAndRejectsStaleCandidates() {
        var pool = new TerrainRanges(8);
        var owner = solid();
        var vao = bind(pool, owner);
        var stale = pool.allocate(owner, 4, owner.revision(), null);
        assertThrows(IllegalStateException.class, () -> solid().bind(stale, BUFFER, vao));
        owner.beginUpload(null);
        assertThrows(IllegalStateException.class, () -> owner.bind(stale, BUFFER, vao));
        stale.retire();
        assertNull(pool.allocate(owner, 4, owner.revision(), null));
        assertTrue(owner.virtual());
        owner.uploadedDedicated();
        assertFalse(owner.virtual());
        assertEquals(0, vao.copies);
        assertEquals(4, pool.directPending());
    }

    private static TerrainGeometry solid() {
        return new TerrainGeometry(false, false, false, true);
    }

    private static Vao bind(TerrainRanges pool, TerrainGeometry owner) {
        var slot = pool.allocate(owner, 4, owner.revision(), null);
        assertNotNull(slot);
        var vao = new Vao();
        owner.bind(slot, BUFFER, vao);
        return vao;
    }

    private static final class Vao implements TerrainGeometry.VertexBinding {
        long offset;
        int copies;
        boolean failCopy;

        @Override
        public void bind(int buffer, long offset) {
            assertEquals(BUFFER, buffer);
            this.offset = offset;
        }

        @Override
        public void materialize(int buffer, long offset, int bytes) {
            assertEquals(BUFFER, buffer);
            assertEquals(this.offset, offset);
            assertEquals(128, bytes);
            if (failCopy) throw new IllegalStateException("simulated private allocation failure");
            copies++;
        }
    }

    private static final class Fence implements ResourceRetirementQueue.Completion {
        boolean complete, closed;
        @Override public boolean isComplete() { return complete; }
        @Override public void await() { fail("unexpected blocking collection"); }
        @Override public void close() { closed = true; }
    }
}

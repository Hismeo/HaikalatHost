package com.haikalat.host.renderer.terrain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainRangesTest {
    @Test
    void failedSearchIsAnUpperBoundUntilARealReturnNotJustRetirement() throws Exception {
        var pool = new TerrainRanges(16);
        var visible = new TerrainRanges.Visibility();
        visible.visit(1, false);
        var geometry = resident(pool, visible, 12);
        for (int i = 0; i < 1000; i++) assertNull(allocate(pool, visible, 5 + i % 4));
        assertEquals(1, pool.failedSearches());
        assertEquals(12, resident(pool, visible, 4).slot.offset());
        assertNull(pool.drain(1)); // a full, genuinely visible working set
        assertEquals(0, pool.evictions());
        geometry.invalidate();
        assertEquals(1, visible.epoch());
        var release = pool.drain(1);
        assertNotNull(release);
        assertNull(allocate(pool, visible, 12));
        assertEquals(1, pool.failedSearches());
        assertEquals(16, pool.snapshot().allocatedUnits());
        release.close();
        assertEquals(4, pool.snapshot().allocatedUnits());
        assertEquals(0, resident(pool, visible, 12).slot.offset());
    }

    @Test
    void pressureEvictsOnlyColdSlotsAndProtectsCompleteReplaysAcrossFrames() throws Exception {
        var pool = new TerrainRanges(16);
        var solid = new TerrainRanges.Visibility();
        var cutout = new TerrainRanges.Visibility();
        solid.visit(1, false);
        cutout.visit(1, false);
        var replayed = resident(pool, solid, 4);
        var cold = resident(pool, cutout, 8);
        var visible = resident(pool, cutout, 4);
        assertNull(pool.drain(1));
        solid.visit(2, true);
        cutout.visit(2, false);
        assertTrue(visible.slot.use(pool, visible.revision(), cutout));
        assertNull(allocate(pool, cutout, 6));
        var retired = pool.drain(2);
        assertNotNull(retired);
        assertNull(cold.slot);
        assertNotNull(replayed.slot);
        assertNotNull(visible.slot);
        assertEquals(0, solid.epoch());
        assertEquals(0, cutout.epoch()); // the evicted range did not occur in the latest cutout scan
        assertEquals(1, pool.evictions());
        assertNull(allocate(pool, cutout, 6));
        assertNull(pool.drain(2));
        retired.close();
        assertEquals(4, resident(pool, cutout, 6).slot.offset());
        pool.detachAll();
        assertNull(replayed.slot);
        assertNull(visible.slot);
    }

    @Test
    void indexRetirementDoesNotInvalidateTheVertexMirrorAndOldWorldCannotBeReused() throws Exception {
        var vertices = new TerrainRanges(8);
        var indices = new TerrainRanges(12);
        var layer = new TerrainRanges.Visibility();
        layer.visit(1, false);
        var mesh = new TerrainGeometry(false, true);
        mesh.slot = vertices.allocate(mesh, 8, mesh.revision(), layer);
        mesh.indexSlot = indices.allocate(mesh, 12, mesh.indexRevision(), layer);
        mesh.beginResort(null);
        assertEquals(1, layer.epoch());
        assertNotNull(mesh.slot);
        assertNull(mesh.indexSlot);
        assertNull(vertices.drain(1));
        indices.drain(1).close();
        assertEquals(0, indices.snapshot().allocatedUnits());
        var old = mesh.slot;
        assertFalse(old.use(new TerrainRanges(8), mesh.revision(), layer));
        assertNull(mesh.slot);
        old.retire(); // idempotent
        assertEquals(2, layer.epoch());
        vertices.drain(1).close();
        assertEquals(0, vertices.snapshot().allocatedUnits());
    }

    @Test
    void replayProofIsLocalToTheLastScanAndRevokedOnSharingOrBackingChange() {
        var vertices = new TerrainRanges(16);
        var solid = new TerrainRanges.Visibility();
        var cutout = new TerrainRanges.Visibility();
        solid.visit(10, false);
        cutout.visit(10, false);
        var shared = resident(vertices, solid, 4);
        var other = resident(vertices, cutout, 4);
        solid.visit(11, true);
        other.invalidate();
        assertEquals(0, solid.epoch());
        assertEquals(1, cutout.epoch());
        cutout.visit(11, false);
        assertTrue(shared.slot.use(vertices, shared.revision(), cutout));
        assertEquals(1, solid.epoch()); // previous owner must rescan before sharing the range again
        assertEquals(1, cutout.epoch());
        cutout.visit(12, true);
        shared.invalidate();
        assertEquals(1, solid.epoch());
        assertEquals(2, cutout.epoch());
    }

    private static TerrainGeometry resident(TerrainRanges pool, TerrainRanges.Visibility layer, int units) {
        var mesh = allocate(pool, layer, units);
        assertNotNull(mesh);
        return mesh;
    }

    private static TerrainGeometry allocate(TerrainRanges pool, TerrainRanges.Visibility layer, int units) {
        var mesh = new TerrainGeometry(false, false);
        mesh.slot = pool.allocate(mesh, units, mesh.revision(), layer);
        return mesh.slot == null ? null : mesh;
    }
}

package com.haikalat.host.renderer.terrain;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** A separate byte-ownership oracle. Every old address remains occupied until the
 * corresponding simulated GPU completion, even after the VAO has changed. */
class GeometryLifetimeTest {
    private final TerrainRanges pool = new TerrainRanges(512, 1536, 1024, 4, (b, n) -> true, ArenaLayout.RELOCATE);
    private final int[][] memory = {new int[512], new int[1024]};
    private final ArrayList<Span> active = new ArrayList<>();
    private final ArrayDeque<AutoCloseable> fences = new ArrayDeque<>();
    private final TerrainRanges.Visibility[] views = new TerrainRanges.Visibility[4];
    private final Mesh[] owners = new Mesh[96];
    private int serial, moves, materializations, refused, mirrors;

    private record Span(int block, int first, int units, int tag) {}

    private void check(int block, int first, int units, int tag) {
        for (int i = first; i < first + units; i++) assertEquals(tag, memory[block][i], "Wrong generation");
    }

    private void write(int block, int first, int units, int tag) {
        check(block, first, units, 0);
        Arrays.fill(memory[block], first, first + units, tag);
        active.add(new Span(block, first, units, tag));
    }

    private int move(int block, int first, int target, int start, int units) {
        int tag = memory[block][first];
        assertNotEquals(0, tag);
        check(block, first, units, tag);
        write(target, start, units, tag);
        moves++;
        return target + 1;
    }

    private final class Mesh implements TerrainGeometry.VertexBinding {
        final TerrainGeometry geometry;
        int tag, block = -1, start, length;

        Mesh(int layer) { geometry = new TerrainGeometry(false, TerrainLayer.values()[layer], false); }

        @Override public void bind(int name, long offset) {
            block = name - 1;
            start = Math.toIntExact(offset / 32);
            check(block, start, length, tag);
        }

        @Override public void materialize(int name, long offset, int bytes) {
            assertEquals(block + 1, name);
            assertEquals(start * 32L, offset);
            assertEquals(length * 32, bytes);
            check(block, start, length, tag);
            block = -1;
            materializations++;
        }

        void upload(Field prospective, int units) throws IllegalAccessException {
            // Supply only the validated size. Native MeshData and VAO calls belong to ArenaProbe.
            geometry.beginUpload(null);
            prospective.setInt(geometry, units);
            tag = ++serial;
            length = units;
            var slot = geometry.sorted() ? null : pool.allocate(geometry, units, geometry.revision(), null);
            if (slot == null) {
                if (!geometry.sorted()) refused++;
                block = -1;
                geometry.uploadedDedicated();
            } else {
                write(slot.block(), slot.offset(), units, tag);
                geometry.bind(slot, slot.block() + 1, this);
            }
            geometry.finishUpload(11, geometry.sorted() ? 12 : 0);
        }

        void draw() {
            if (geometry.vertices() == 0) return;
            int layer = geometry.layer().ordinal();
            pool.budget().observe(layer, length);
            if (geometry.slot == null) {
                var slot = pool.allocate(geometry, length, geometry.revision(), views[layer]);
                if (slot == null) return; // the private VBO still services this draw
                write(slot.block(), slot.offset(), length, tag);
                geometry.slot = slot;
                mirrors++;
            }
            assertTrue(geometry.slot.use(pool, geometry.revision(), views[layer]));
        }
    }

    private void boundary(int frame) throws Exception {
        pool.rebalance(this::move);
        var completion = pool.drain(frame);
        var released = new ArrayList<>(active);
        int total = 0, unique = 0;
        for (Mesh mesh : owners) {
            var slot = mesh.geometry.slot;
            assertEquals(mesh.block >= 0, mesh.geometry.virtual());
            if (slot == null) continue;
            if (slot.virtual()) {
                assertEquals(mesh.block, slot.block());
                assertEquals(mesh.start, slot.offset());
                unique += slot.units();
            }
            total += slot.units();
            check(slot.block(), slot.offset(), slot.units(), mesh.tag);
            assertTrue(released.remove(new Span(slot.block(), slot.offset(), slot.units(), mesh.tag)));
        }
        assertEquals(total, pool.budget().used());
        assertEquals(unique, pool.directLive());
        assertEquals(released.isEmpty(), completion == null);
        active.removeAll(released);
        if (completion != null) fences.add(() -> {
            completion.close();
            for (Span span : released) {
                check(span.block, span.first, span.units, span.tag);
                Arrays.fill(memory[span.block], span.first, span.first + span.units, 0);
            }
        });
        if (frame % 5 == 0) while (!fences.isEmpty()) fences.removeFirst().close();
        int occupied = 0;
        for (int[] block : memory) for (int tag : block) if (tag > 0) occupied++;
        assertEquals(occupied, pool.snapshot().allocatedUnits());
    }

    @Test void mixedOwnershipAcrossMovementResetsAndLongGpuBacklogs() throws Exception {
        Field prospective = TerrainGeometry.class.getDeclaredField("prospectiveVertices");
        prospective.setAccessible(true);
        var random = new Random(20261216);
        for (int i = 0; i < owners.length; i++) owners[i] = new Mesh(i % 4);
        for (int i = 0; i < views.length; i++) views[i] = new TerrainRanges.Visibility();
        for (int frame = 1; frame < 400; frame++) {
            for (var view : views) view.visit(frame, false);
            if (frame == 1) {
                for (int i = 0; i < 18; i++) owners[i].upload(prospective, 32);
            } else {
                // Independent opaque index uploads require a private VBO even if
                // earlier retirements have already covered the frame's shortage.
                if (frame == 2) owners[0].geometry.invalidate();
                for (int i = 0; i < 12; i++) {
                    var mesh = owners[random.nextInt(owners.length)];
                    if (random.nextInt(4) == 0) mesh.geometry.resetSection();
                    else mesh.upload(prospective, 4 * (1 + random.nextInt(13)));
                }
            }
            for (Mesh mesh : owners) if (frame == 1 || random.nextInt(3) == 0) mesh.draw();
            boundary(frame);
        }
        assertTrue(moves > 0, "No cross-block copies");
        assertTrue(mirrors > 0, "No mirror requests");
        assertTrue(refused > 0, "No direct fallback");
        assertTrue(materializations > 0, "No migration to original name");
        for (var mesh : owners) {
            mesh.geometry.close();
            mesh.block = -1; // vanilla has deleted the VAO, no materialization on close
        }
        boundary(400);
        assertTrue(active.isEmpty());
        assertTrue(fences.isEmpty());
        assertEquals(0, pool.snapshot().allocatedUnits());
        assertEquals(0, pool.directPending());
        pool.detachAll();
    }
}

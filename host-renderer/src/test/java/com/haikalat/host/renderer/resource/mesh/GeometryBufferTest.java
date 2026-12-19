package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.input.WeatherInput;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.terrain.Inputs;
import com.haikalat.host.renderer.weather.WeatherRenderer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import static com.haikalat.host.renderer.resource.mesh.GeometryBuffer.Storage.*;
import static org.junit.jupiter.api.Assertions.*;

class GeometryBufferTest {
    private static GeometryBuffer buffer(Counters stats, boolean gpu) {
        var terrain = new RenderOptions.Terrain(1, false, false, false);
        return new GeometryBuffer(new RenderOptions(terrain, gpu, gpu, gpu,
                RenderOptions.Stream.ORPHAN, true, 0), stats);
    }

    private static void quad(GeometryBuffer page, float x) {
        for (int i = 0; i < 4; i++) page.vertex(x, i, 0, 42, 0, 1, 218);
    }

    @Test void uploadBorrowsReadOnlyBytesWithoutChangingTheWriterAfterGrowth() {
        var cpu = buffer(new Counters(), false);
        try (cpu) {
            cpu.begin(0);
            cpu.batch(Slot.MAIN, Style.LINE, 0, Fog.NONE);
            for (int i = 0; i < 1025; i++) quad(cpu, i);
            assertEquals(1, cpu.seal());
            var data = cpu.vertices();
            var upload = data.upload();
            assertTrue(upload.isReadOnly());
            assertEquals(4100 * VertexFormat.BYTES, upload.remaining());
            assertEquals(1024, upload.getFloat(4096 * VertexFormat.BYTES));
            upload.position(upload.limit());
            assertEquals(4100, data.size());
            assertEquals(data.length(), data.upload().remaining());
        }
        cpu.close();
        assertThrows(IllegalStateException.class, () -> cpu.begin(1));
    }

    @Test void failedSubmissionAndForeignThreadCannotStealTheWriter() {
        try (var cpu = buffer(new Counters(), false)) {
            cpu.begin(0);
            cpu.batch(Slot.MAIN, Style.LINE, 0, Fog.NONE);
            var foreign = new FutureTask<>(() -> { quad(cpu, 12); return null; });
            Thread.ofPlatform().start(foreign);
            assertInstanceOf(IllegalStateException.class, assertThrows(ExecutionException.class, foreign::get).getCause());
            assertEquals(0, cpu.vertices().size());
            quad(cpu, 1);
            assertEquals(1, cpu.seal());
            cpu.consumed();
            assertThrows(IllegalArgumentException.class, () -> {
                try (var upload = cpu.lock()) {
                    assertEquals(4, cpu.vertices().size());
                    throw new IllegalArgumentException("aborted");
                }
            });
            cpu.batch(Slot.MAIN, Style.LINE, 0, Fog.NONE);
            quad(cpu, 2);
            assertEquals(1, cpu.seal());
            assertEquals(0, cpu.run(0).first());
            assertEquals(2, cpu.vertices().data().getFloat(0));
        }
    }

    @Test void sealedRangesOwnFinalPositionsColorsAndLightWithoutAContext() {
        try (var cpu = buffer(new Counters(), true)) {
            cpu.begin(0);
            cpu.batch(Slot.MAIN, Style.MODEL, 5, Fog.NONE);
            quad(cpu, 13);
            cpu.batch(Slot.PARTICLES, Style.PARTICLE, 7, Fog.NONE);
            var a = new Vector3f(3, 4, 5);
            cpu.billboard(2, 5, 7, 8, a, a, 32, 241, 0, 0, 1, 1);
            a.zero();
            assertEquals(2, cpu.seal());
            assertEquals(VERTEX, cpu.run(0).storage());
            assertEquals(PARTICLE, cpu.run(1).storage());
            assertEquals(7, cpu.run(1).texture());
            assertEquals(13f, cpu.vertices().data().getFloat(0));
            assertEquals(42, cpu.vertices().data().getInt(12));
            assertEquals(218, cpu.vertices().data().getInt(24));
            assertEquals(3f, cpu.billboards().data().getFloat(16));
            assertEquals(241, cpu.billboards().data().getInt(44));
            assertThrows(IllegalStateException.class, () -> cpu.batch(Slot.MAIN, Style.LINE, 0, Fog.NONE));
            assertThrows(IllegalStateException.class, () -> cpu.begin(1));
            cpu.consumed();
            cpu.batch(Slot.MAIN, Style.LINE, 0, Fog.NONE);
            for (int i = 0; i < 1024; i++) quad(cpu, i);
            assertEquals(1, cpu.seal());
            assertEquals(4, cpu.run(0).first());
            assertEquals(13f, cpu.vertices().data().getFloat(0));
            cpu.consumed();
            try (var upload = cpu.lock()) {
                assertThrows(IllegalStateException.class, () -> cpu.batch(Slot.MAIN, Style.LINE, 0, Fog.NONE));
                assertThrows(IllegalStateException.class, cpu::consumed);
                assertThrows(IllegalStateException.class, cpu::reset);
                assertThrows(IllegalStateException.class, cpu::end);
                assertThrows(IllegalStateException.class, cpu::lock);
                assertThrows(IllegalStateException.class, cpu::close);
            }
            assertEquals(0, cpu.vertices().size());
            var first = cpu.vertices();
            cpu.end();
            cpu.begin(1);
            assertNotSame(first, cpu.vertices());
            assertEquals(0, cpu.vertices().size());
            cpu.end();
        }
    }

    @Test void modelsAndTextCanInterleaveWithVerticesWithoutUploadingDuringCollection() {
        var stats = new Counters();
        var data = new float[Geometry.STRIDE];
        data[1] = 1;
        var shape = new Geometry(data);
        try (var cpu = buffer(stats, true)) {
            cpu.begin(1);
            var pose = new Matrix4f().translation(4, 0, 0);
            cpu.batch(Slot.MAIN, Style.MODEL, 2, Fog.NONE);
            quad(cpu, 2);
            assertTrue(cpu.model(shape, null, pose, pose, -1, 100, false));
            quad(cpu, 3);
            var label = new GlyphRun();
            label.addKey(42, 1, 0, -1, 0, false);
            cpu.text(pose, label, 0, 0, 240, 1, Fog.NONE, Style.TEXT, Style.GLYPH, 0);
            pose.identity();
            label.clear();
            assertEquals(4, cpu.seal());
            assertEquals(VERTEX, cpu.run(0).storage());
            assertEquals(MODEL, cpu.run(1).storage());
            assertEquals(4f, cpu.models().data().getFloat(36));
            assertEquals(4, cpu.run(2).first());
            assertEquals(TEXT, cpu.run(3).storage());
            assertEquals(42, cpu.run(3).text().line.get(0).key);
            assertEquals(4f, cpu.run(3).text().pose.m30());
            assertEquals(0, stats.modelUploads);
            assertNotNull(cpu.shapes().pending(cpu.shape(0)));
            cpu.end();
        }
    }

    @Test void weatherSamplesOnlyUnblockedColumnsAndCanReplayAfterTheSourceChanges() {
        for (boolean gpu : new boolean[]{false, true}) {
            var weather = new WeatherRenderer();
            var scene = new WeatherInput() {
                int heightReads, falls, lights;
                public Border border() { throw new AssertionError(); }
                public boolean fancy() { return false; }
                public void heights(int x, int z, int side, int[] out) {
                    heightReads++;
                    assertEquals(11, side);
                    Arrays.fill(out, 100);
                    out[0] = out[1] = out[60] = 0;
                }
                public Fall fall(int x, int y, int z, int bottom) { return ++falls == 1 ? Fall.RAIN : Fall.SNOW; }
                public int light(int x, int y, int z) { lights++; return 98; }
                public int rainTexture() { return 31; }
                public int snowTexture() { return 32; }
            };
            try (var cpu = buffer(new Counters(), gpu)) {
                cpu.begin(0);
                var frame = Inputs.frame(.5, 1, .5);
                weather.collect(cpu, frame, scene, 0, Fog.NONE, false);
                assertFalse(cpu.pending());
                weather.collect(cpu, frame, scene, 1, Fog.NONE, true);
                assertEquals(1, scene.heightReads);
                assertEquals(2, scene.falls);
                assertEquals(2, scene.lights);
                assertEquals(2, cpu.seal());
                assertEquals(gpu ? WEATHER : VERTEX, cpu.run(0).storage());
                assertEquals(gpu ? 1 : 4, cpu.run(1).length());
                assertEquals(31, cpu.run(0).texture());
                assertEquals(32, cpu.run(1).texture());
                assertEquals(Slot.WEATHER, cpu.run(1).slot());
                cpu.end();
            }
        }
    }
}

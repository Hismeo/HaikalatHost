package com.haikalat.host.renderer.entity;

import com.haikalat.benchmark.api.BenchmarkPreset;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.lang.invoke.MethodHandles;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

/** Compare per-vertex expansion with checked, shared corners under continuously changing poses. */
public final class CubePreset implements BenchmarkPreset {
    @Override public String id() { return "host-cube-positions"; }
    @Override public List<String> variants() { return List.of("per-vertex", "shared"); }
    @Override public Workload open(String variant) {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        return new Batch(variant.equals("shared"));
    }

    private record Vertex(Vector3f pos, float u, float v) {}
    private record Polygon(Vertex[] vertices, Vector3f normal) {}
    private record Cube(Polygon[] polygons) {
        static CubeGeometry.Layout layout() { return CubeGeometry.Layout.link(MethodHandles.lookup()); }
    }

    private static Cube cube(SplittableRandom random) {
        var points = new Vector3f[8];
        float sx = random.nextFloat(1, 15), sy = random.nextFloat(1, 15), sz = random.nextFloat(1, 15);
        for (int i = 0; i < points.length; i++) {
            points[i] = new Vector3f((i & 1) == 0 ? -sx : sx, (i & 2) == 0 ? -sy : sy, (i & 4) == 0 ? -sz : sz);
        }
        var faces = new Polygon[6];
        int[] order = {0, 4, 6, 2, 1, 3, 7, 5, 0, 1, 5, 4, 2, 6, 7, 3, 0, 2, 3, 1, 4, 5, 7, 6};
        for (int f = 0; f < faces.length; f++) {
            var row = new Vertex[4];
            for (int j = 0; j < 4; j++) row[j] = new Vertex(points[order[f * 4 + j]], random.nextFloat(), random.nextFloat());
            faces[f] = new Polygon(row, new Vector3f().setComponent(f / 2, (f & 1) == 1 ? 1 : -1));
        }
        return new Cube(faces);
    }

    private static final class Batch implements Workload {
        private static final int COUNT = 64 * 12;
        private final Cube[] models = new Cube[12];
        private final CubeGeometry[] meshes = new CubeGeometry[12];
        private final Matrix4f[] poses = new Matrix4f[COUNT];
        private final Vector3f[] transformed = CubeGeometry.scratch();
        private final float[] output = new float[COUNT * 24 * 5], expected;
        private final boolean shared;

        Batch(boolean shared) {
            this.shared = shared;
            var rng = new SplittableRandom(2341);
            var layout = Cube.layout();
            for (int i = 0; i < models.length; i++) meshes[i] = layout.read(models[i] = cube(rng));
            for (int i = 0; i < COUNT; i++) {
                poses[i] = new Matrix4f().translate(i % 8, i % 3, -8 - i % 4)
                        .rotateXYZ(rng.nextFloat(), rng.nextFloat(), rng.nextFloat()).scale(.75f, 1.5f, -1f);
            }
            expand(false);
            expected = output.clone();
        }

        @Override public void reset() { Arrays.fill(output, Float.NaN); }
        @Override public long execute() {
            expand(shared);
            return Float.floatToRawIntBits(output[output.length - 3]);
        }

        private void expand(boolean reuse) {
            int at = 0;
            for (int i = 0; i < COUNT; i++) {
                int index = i % models.length;
                var matrix = poses[i];
                var mesh = meshes[index];
                if (reuse && mesh.current()) {
                    mesh.transform(matrix, transformed);
                    for (int j = 0; j < mesh.vertexCount(); j++) {
                        at = store(at, transformed[mesh.index(j)], mesh.u(j), mesh.v(j));
                    }
                } else {
                    for (var face : models[index].polygons) for (var vertex : face.vertices) {
                        var p = vertex.pos;
                        var v = matrix.transformPosition(p.x / 16, p.y / 16, p.z / 16, transformed[0]);
                        at = store(at, v, vertex.u, vertex.v);
                    }
                }
            }
        }

        private int store(int at, Vector3f p, float u, float v) {
            output[at] = p.x;
            output[at + 1] = p.y;
            output[at + 2] = p.z;
            output[at + 3] = u;
            output[at + 4] = v;
            return at + 5;
        }

        @Override public void validate(long result) {
            if (!Arrays.equals(expected, output)) throw new IllegalStateException("Different cube positions or UV");
        }
    }
}

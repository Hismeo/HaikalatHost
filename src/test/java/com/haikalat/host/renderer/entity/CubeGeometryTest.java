package com.haikalat.host.renderer.entity;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class CubeGeometryTest {
    private record Vertex(Vector3f pos, float u, float v) {}
    private record Polygon(Vertex[] vertices, Vector3f normal) {}
    private record Cube(Polygon[] polygons) {
        static CubeGeometry.Layout layout() { return CubeGeometry.Layout.link(MethodHandles.lookup()); }
    }
    private static final class Mutable {
        private Polygon[] polygons;
        static CubeGeometry.Layout layout() { return CubeGeometry.Layout.link(MethodHandles.lookup()); }
    }

    private static Polygon face(Vector3f a, Vector3f b, Vector3f c, Vector3f d) {
        return new Polygon(new Vertex[]{new Vertex(a, 1, 0), new Vertex(b, 0, 0),
                new Vertex(c, 0, 1), new Vertex(d, 1, 1)}, new Vector3f(0, 1, 0));
    }

    @Test
    void transformOnlySharedReferencesAndObserveInPlaceChanges() {
        var a = new Vector3f(1, 2, -3);
        var b = new Vector3f(a);
        var c = new Vector3f(0, -2, 18);
        var d = new Vector3f(-0.0f, 2, 1);
        var cube = new Cube(new Polygon[]{face(a, b, c, d), face(c, d, b, a)});
        var layout = Cube.layout();
        assertNotNull(layout);
        var mesh = layout.read(cube);
        assertNotNull(mesh);
        assertNotEquals(mesh.index(0), mesh.index(1));
        assertEquals(mesh.index(0), mesh.index(7));
        var positions = CubeGeometry.scratch();
        var random = new SplittableRandom(84);
        for (int i = 0; i < 128; i++) {
            var pose = new Matrix4f().translate(.125f, i, -i).rotateXYZ(random.nextFloat(), i, random.nextFloat())
                    .scale(i % 2 == 0 ? -1f : 1f, .5f, .375f);
            b.x += .25f;
            cube.polygons[0].normal.set(1, i, -2);
            assertTrue(mesh.current());
            mesh.transform(pose, positions);
            assertSame(cube.polygons[0].normal, mesh.normal(0));
            for (int j = 0; j < 8; j++) {
                Vertex vertex = cube.polygons[j / 4].vertices[j % 4];
                var p = vertex.pos;
                assertEquals(pose.transformPosition(p.x / 16, p.y / 16, p.z / 16, new Vector3f()),
                        positions[mesh.index(j)]);
                assertEquals(vertex.u, mesh.u(j));
                assertEquals(vertex.v, mesh.v(j));
            }
        }
        var row = cube.polygons[1].vertices;
        var before = row[2];
        row[2] = new Vertex(before.pos, 0, .75f);
        assertFalse(mesh.current());
        row[2] = before;
        assertTrue(mesh.current());
        cube.polygons[1] = face(a, b, c, d);
        assertFalse(mesh.current());
    }

    @Test
    void unknownFieldsOrNonStockTopologyHaveNoFastPath() {
        assertNull(Mutable.layout());
        assertNull(CubeGeometry.Layout.link(MethodHandles.lookup()));
        var layout = Cube.layout();
        assertNotNull(layout);
        assertNull(layout.read(new Cube(new Polygon[0])));
        assertNull(layout.read(new Cube(new Polygon[7])));
        assertNull(layout.read(new Cube(new Polygon[]{null})));
        assertNull(layout.read(new Cube(new Polygon[]{new Polygon(new Vertex[3], new Vector3f())})));
        var faces = new Polygon[3];
        for (int i = 0; i < faces.length; i++) {
            faces[i] = face(new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f());
        }
        assertNull(layout.read(new Cube(faces)));
    }
}

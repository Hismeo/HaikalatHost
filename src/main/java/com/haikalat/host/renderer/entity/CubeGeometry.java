package com.haikalat.host.renderer.entity;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Modifier;
import java.util.Arrays;

/** Stock cube topology, without a camera, pose, colour, light or GL object. */
public final class CubeGeometry {
    private final Object[] faces, originalFaces, originalVertices;
    private final Object[][] vertices;
    private final Vector3f[] normals, corners;
    private final byte[] indices;
    private final float[] uv;
    private int unique;

    private CubeGeometry(Object[] faces) {
        this.faces = faces;
        originalFaces = faces.clone();
        vertices = new Object[faces.length][];
        originalVertices = new Object[faces.length * 4];
        normals = new Vector3f[faces.length];
        corners = new Vector3f[8];
        indices = new byte[faces.length * 4];
        uv = new float[faces.length * 8];
    }

    /**
     * Link inside the stock Cube's own lookup. Its nested Polygon and Vertex types
     * have no public names in 1.21.1. Do not widen access or open a module. Only
     * read final fields. Any different layout falls through to Cube.compile.
     */
    public static final class Layout {
        private final VarHandle polygons, vertices, normal, pos, u, v;

        private Layout(MethodHandles.Lookup lookup) throws ReflectiveOperationException {
            polygons = field(lookup, lookup.lookupClass(), "polygons", Object[].class);
            var polygon = polygons.varType().getComponentType();
            vertices = field(lookup, polygon, "vertices", Object[].class);
            normal = field(lookup, polygon, "normal", Vector3f.class);
            var vertex = vertices.varType().getComponentType();
            pos = field(lookup, vertex, "pos", Vector3f.class);
            u = field(lookup, vertex, "u", float.class);
            v = field(lookup, vertex, "v", float.class);
        }

        private static VarHandle field(MethodHandles.Lookup lookup, Class<?> type, String name, Class<?> expected)
                throws ReflectiveOperationException {
            var source = type.getDeclaredField(name);
            if (!Modifier.isFinal(source.getModifiers()) || Modifier.isStatic(source.getModifiers())
                    || !expected.isAssignableFrom(source.getType())) throw new NoSuchFieldException(name);
            return lookup.unreflectVarHandle(source);
        }

        public static Layout link(MethodHandles.Lookup lookup) {
            try {
                return new Layout(lookup);
            } catch (ReflectiveOperationException | SecurityException unsupported) {
                return null;
            }
        }

        public CubeGeometry read(Object cube) {
            Object[] faces = (Object[]) polygons.get(cube);
            if (faces == null || faces.length < 1 || faces.length > 6) return null;
            var result = new CubeGeometry(faces);
            for (int f = 0; f < faces.length; f++) {
                Object polygon = faces[f];
                if (polygon == null || polygon.getClass() != polygons.varType().getComponentType()) return null;
                var axis = (Vector3f) normal.get(polygon);
                Object[] points = (Object[]) vertices.get(polygon);
                if (axis == null || axis.getClass() != Vector3f.class || points == null || points.length != 4) return null;
                result.normals[f] = axis;
                result.vertices[f] = points;
                for (int j = 0; j < 4; j++) {
                    var vertex = points[j];
                    if (vertex == null || vertex.getClass() != vertices.varType().getComponentType()) return null;
                    var point = (Vector3f) pos.get(vertex);
                    if (point == null || point.getClass() != Vector3f.class) return null;
                    int at = f * 4 + j;
                    int i = 0;
                    while (i < result.unique && result.corners[i] != point) i++;
                    if (i == result.corners.length) return null;
                    if (i == result.unique) result.corners[result.unique++] = point;
                    result.originalVertices[at] = vertex;
                    result.indices[at] = (byte) i;
                    result.uv[at * 2] = (float) u.get(vertex);
                    result.uv[at * 2 + 1] = (float) v.get(vertex);
                }
            }
            return result;
        }
    }

    /** Array entries may be replaced even though the fields themselves are final. */
    public boolean current() {
        for (int i = 0; i < faces.length; i++) {
            if (faces[i] != originalFaces[i]) return false;
            var row = vertices[i];
            int at = i * 4;
            if (row[0] != originalVertices[at] || row[1] != originalVertices[at + 1]
                    || row[2] != originalVertices[at + 2] || row[3] != originalVertices[at + 3]) return false;
        }
        return true;
    }

    public int vertexCount() { return indices.length; }
    public int index(int i) { return indices[i]; }
    public Vector3f normal(int face) { return normals[face]; }
    public float u(int i) { return uv[i * 2]; }
    public float v(int i) { return uv[i * 2 + 1]; }

    /** Mutable vectors are live. Only identical source references may share a transform. */
    public void transform(Matrix4f matrix, Vector3f[] out) {
        for (int i = 0; i < unique; i++) {
            Vector3f p = corners[i];
            matrix.transformPosition(p.x() / 16f, p.y() / 16f, p.z() / 16f, out[i]);
        }
    }

    public static Vector3f[] scratch() {
        var output = new Vector3f[8];
        Arrays.setAll(output, i -> new Vector3f());
        return output;
    }
}

package com.haikalat.host.renderer.terrain;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class QuadFacesTest {
    private static void rectangle(ByteBuffer b, int axis, boolean positive, float plane) {
        for (int i : positive ? new int[]{0, 1, 3, 2} : new int[]{0, 2, 3, 1}) {
            float[] xyz = new float[3];
            xyz[axis] = plane;
            xyz[(axis + 1) % 3] = i & 1;
            xyz[(axis + 2) % 3] = i >>> 1;
            int at = b.position();
            b.putFloat(xyz[0]).putFloat(xyz[1]).putFloat(xyz[2]).position(at + 32);
        }
    }

    @Test
    void bothWindingsAndEveryMaskKeepTheExactOriginalTriangleOrder() {
        var mesh = ByteBuffer.allocate(7 + 6 * 128).order(ByteOrder.nativeOrder()).position(7);
        for (int face = 0; face < 6; face++) rectangle(mesh, face / 2, (face & 1) != 0, 4);
        mesh.flip().position(7);
        var faces = QuadFaces.read(mesh, 24);
        assertNotNull(faces);
        assertEquals(7, mesh.position());
        for (ByteOrder order : new ByteOrder[]{ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN}) {
            var indices = ByteBuffer.allocate(72).order(order);
            for (int mask = 0; mask < 64; mask++) {
                faces.write(indices.clear(), mask);
                assertEquals(6 - Integer.bitCount(mask), faces.remaining(mask));
                assertEquals(12 * faces.remaining(mask), indices.position());
                indices.flip();
                for (int i = 0; i < 6; i++) {
                    if ((mask & 1 << i) != 0) continue;
                    for (int k : new int[]{0, 1, 2, 2, 3, 0}) assertEquals(i * 4 + k, indices.getShort());
                }
                assertFalse(indices.hasRemaining());
            }
        }
    }

    @Test
    void protectsTheLastUnsignedIndexAndUnclassifiedGeometry() {
        var mesh = ByteBuffer.allocate(32 * 65536).order(ByteOrder.nativeOrder());
        for (int q = 0; q < 16384; q++) rectangle(mesh, 0, q == 16383, 2);
        mesh.flip();
        mesh.putFloat(0, Float.NaN);
        mesh.putFloat(128, 42); // non-planar
        mesh.putFloat(256 + 32 + 8, .25f); // rotated away from its corner
        var faces = QuadFaces.read(mesh, 65536);
        assertNotNull(faces);
        assertEquals(4, faces.remaining(1));
        var out = ByteBuffer.allocate(48).order(ByteOrder.nativeOrder());
        faces.write(out, 1);
        assertEquals(65535, Short.toUnsignedInt(out.getShort(44)));
        assertNull(QuadFaces.read(mesh, 65540));
        assertNull(QuadFaces.read(mesh, 65532));
    }

    @Test
    void hiddenRunNeedsProofForEveryQuadAndReusesOnlyRelevantMaskBits() {
        var mesh = ByteBuffer.allocate(256).order(ByteOrder.nativeOrder());
        rectangle(mesh, 0, false, 0);
        rectangle(mesh, 2, true, 12);
        mesh.flip();
        var faces = QuadFaces.read(mesh, 8);
        assertNotNull(faces);
        assertEquals(33, faces.relevant(63));
        assertTrue(faces.entirelyHidden(33));
        assertEquals(0, faces.remaining(33));
        assertFalse(faces.entirelyHidden(32));
        mesh.putFloat(0, Float.NaN);
        var unknown = QuadFaces.read(mesh, 8);
        assertNotNull(unknown);
        assertEquals(32, unknown.relevant(63));
        assertFalse(unknown.entirelyHidden(63));
        assertEquals(1, unknown.remaining(63));
    }

    @Test
    void eyeCellNeedsAnInterveningSectionAndOrdinaryPerspective() {
        assertTrue(QuadFaces.ordinaryEye(29_999_999, 320, -29_999_999));
        assertFalse(QuadFaces.ordinaryEye(0, Double.NaN, 0));
        assertFalse(QuadFaces.ordinaryEye(0, 0, Double.NEGATIVE_INFINITY));
        assertEquals(0, QuadFaces.away(17, -32, 64, 0, 0, 0));
        assertEquals(0, QuadFaces.away(32, -32, 1040, 0, 0, 0));
        assertEquals(0, QuadFaces.away(32, 0, 0, Integer.MAX_VALUE, 0, 0));
        assertEquals(-1, QuadFaces.cell(-0.001));
        assertEquals(-1, QuadFaces.cell(-16));
        assertEquals(0, QuadFaces.away(16, -16, 0, 0, 0, 0));
        assertEquals(2 | 4 | 32, QuadFaces.away(32, -32, 64, 0, 0, 0));
        assertEquals(1 | 8 | 16, QuadFaces.away(-32, 32, -64, 0, 0, 0));
        var view = new FaceView();
        assertFalse(view.accepts());
        view.projection.setPerspective((float) Math.toRadians(75), 1.78f, .05f, 1024);
        view.model.rotateXYZ(.4f, 1.9f, -.4f);
        assertTrue(view.accepts());
        view.model.scale(-1, 1, 1);
        assertFalse(view.accepts());
        view.model.identity().translate(0, 20, 0);
        assertFalse(view.accepts());
        view.model.identity().m10(Float.NaN);
        assertFalse(view.accepts());
    }
}

package com.haikalat.host.renderer.terrain;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Conservative winding and effective-eye proof using the active shader's clip transform. */
final class FaceView {
    final Matrix4f model = new Matrix4f(), projection = new Matrix4f();
    private final Matrix4f clip = new Matrix4f();

    boolean accepts() {
        if (!model.isFinite() || !projection.isFinite() || model.m03() != 0 || model.m13() != 0
                || model.m23() != 0 || model.m33() != 1 || Math.abs(model.m30()) > 1
                || Math.abs(model.m31()) > 1 || Math.abs(model.m32()) > 1) return false;
        return acceptsClip(projection.mul(model, clip));
    }

    private static boolean acceptsClip(Matrix4fc c) {
        // For the ordinary CCW perspective the three spatial rows of clip x,y,w
        // are orthogonal and have a negative determinant. Bound translations as
        // well so their intersection lies within four blocks of the camera.
        double ax = c.m00(), ay = c.m10(), az = c.m20();
        double bx = c.m01(), by = c.m11(), bz = c.m21();
        double wx = c.m03(), wy = c.m13(), wz = c.m23();
        double a2 = ax * ax + ay * ay + az * az;
        double b2 = bx * bx + by * by + bz * bz;
        double w2 = wx * wx + wy * wy + wz * wz;
        return a2 >= .0625 && a2 <= 64 && b2 >= .0625 && b2 <= 64 && w2 >= .99 && w2 <= 1.01
                && Math.abs(ax * bx + ay * by + az * bz) <= .001
                && Math.abs(ax * wx + ay * wy + az * wz) <= .001
                && Math.abs(bx * wx + by * wy + bz * wz) <= .001
                && Math.abs(c.m30()) <= .5 && Math.abs(c.m31()) <= .5 && Math.abs(c.m33()) <= .5
                && ax * (by * wz - bz * wy) + ay * (bz * wx - bx * wz) + az * (bx * wy - by * wx) < 0;
    }
}

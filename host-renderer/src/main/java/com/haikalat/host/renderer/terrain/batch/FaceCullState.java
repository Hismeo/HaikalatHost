package com.haikalat.host.renderer.terrain.batch;

import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.graph.pipeline.IndirectWork;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** The index ranges depend on the eye cell and winding, not the view's yaw or pitch. */
final class FaceCullState implements IndirectWork {
    private final Matrix4f clip = new Matrix4f();
    final Vector3f eyeCell = new Vector3f();
    private final Vector3f resident = new Vector3f();
    private boolean known, eligible, filtered, lastFiltered, dispatch;

    private int changed, partial;
    private boolean remapped;

    void uploaded() {
        changed = 0;
        known = false;
    }

    /** The batch retains one sorted edit list. Two uncommitted edits lose the first list. */
    void patched(int count) {
        if (changed != 0) known = false;
        changed = count;
        remapped = false;
    }

    void remapped(int count) {
        patched(count);
        remapped = true;
    }

    boolean remapped() { return remapped; }

    int partialCount() { return partial; }

    void request(FrameInput f, Matrix4fc view, Matrix4fc projection, int x, int y, int z) {
        eyeCell.set(f.sectionX()*16-x, f.sectionY()*16-y, f.sectionZ()*16-z);
        eligible = Math.abs(f.x()) <= 31_000_000 && Math.abs(f.y()) <= 31_000_000 && Math.abs(f.z()) <= 31_000_000
                && ordinary(projection.mul(view, clip));
    }

    @Override public int prepare(Clip settings) {
        return prepare(eligible && settings.standardWinding()) ? 4 : 0;
    }

    boolean prepare(boolean allow) {
        filtered = allow;
        boolean all = !known || filtered != lastFiltered || filtered && !resident.equals(eyeCell);
        partial = all ? 0 : changed;
        dispatch = all || changed != 0;
        if (dispatch) known = false;
        return dispatch;
    }

    @Override public void submitted() {
        if (!dispatch) return;
        known = true;
        changed = 0;
        lastFiltered = filtered;
        resident.set(eyeCell);
    }

    boolean dispatch() { return dispatch; }
    boolean filtered() { return filtered; }

    // The x/y/w rows of an ordinary perspective bound the effective eye to within
    // four blocks of the camera. Reflected, skewed and orthographic views keep all faces.
    static boolean ordinary(Matrix4fc c) {
        if (!c.isFinite()) return false;
        double ax = c.m00(), ay = c.m10(), az = c.m20();
        double bx = c.m01(), by = c.m11(), bz = c.m21();
        double wx = c.m03(), wy = c.m13(), wz = c.m23();
        double a2 = ax*ax + ay*ay + az*az;
        double b2 = bx*bx + by*by + bz*bz;
        double w2 = wx*wx + wy*wy + wz*wz;
        return a2 >= .0625 && a2 <= 64 && b2 >= .0625 && b2 <= 64 && w2 >= .99 && w2 <= 1.01
                && Math.abs(ax*bx + ay*by + az*bz) <= .001
                && Math.abs(ax*wx + ay*wy + az*wz) <= .001
                && Math.abs(bx*wx + by*wy + bz*wz) <= .001
                && Math.abs(c.m30()) <= .5 && Math.abs(c.m31()) <= .5 && Math.abs(c.m33()) <= .5
                && ax*(by*wz-bz*wy) + ay*(bz*wx-bx*wz) + az*(bx*wy-by*wx) < 0;
    }
}

package com.haikalat.host.renderer.terrain.visibility;

import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.scene.Frustum;

/**
 * A smart flood rooted at the eye moves monotonically on every axis. Once it enters
 * an outer slab or corner all its descendants stay there. Sight lines sample toward
 * the eye, so a cell outside that region cannot depend on samples inside it.
 */
final class TraversalBounds {
    private byte[] directions = new byte[0];
    private int width, radius, excluded;

    int horizontal(int dx, int dz) { return directions[(dz+radius)*width+dx+radius]; }

    /** Recheck only omitted regions. A rotation can expose them without moving the eye. */
    boolean covers(FrameInput frame, Frustum frustum) {
        return excluded == 0 || outside(frame,frustum,excluded) == excluded;
    }

    void reset(FrameInput frame, Frustum frustum, boolean monotone) {
        int r = frame.radius();
        int mask = monotone && r >= 2 ? outside(frame,frustum,-1) : 0;
        if (r == radius && excluded == mask) return;
        excluded = mask;
        if (r != radius) {
            radius = r;
            width = 2*r+1;
            directions = new byte[Math.multiplyExact(width,width)];
        }
        for (int z=-r; z<=r; z++) {
            for (int x=-r; x<=r; x++) {
                directions[(z+r)*width+x+r] = (byte)((within(x-1,z) ? Face.WEST.bit : 0)
                        | (within(x+1,z) ? Face.EAST.bit : 0) | (within(x,z-1) ? Face.NORTH.bit : 0)
                        | (within(x,z+1) ? Face.SOUTH.bit : 0));
            }
        }
    }

    boolean within(int x, int z) {
        int a = Math.max(0, Math.abs(x)-1), b = Math.max(0,Math.abs(z)-1);
        if (a*a+b*b >= radius*radius) return false;
        int sideX = a == 0 ? 0 : Integer.signum(x);
        int sideZ = b == 0 ? 0 : Integer.signum(z);
        return (excluded & bit(sideX,sideZ)) == 0;
    }

    private static int bit(int x, int z) { return 1 << (4 + x + 3*z); }

    // Leave the eye and its immediate neighbors unrestricted. On the center band a
    // path can still turn either way. Test that entire axis, including both corners.
    private static int outside(FrameInput f, Frustum frustum, int wanted) {
        int x=f.sectionX(), z=f.sectionZ(), r=f.radius(), mask=0;
        for (int dz=-1; dz<=1; dz++) {
            for (int dx=-1; dx<=1; dx++) {
                int bit = bit(dx,dz);
                if ((wanted & bit)==0 || dx==0 && dz==0) continue;
                if (!frustum.sections(x+(dx>0 ? 2 : -r),f.minSection(),z+(dz>0 ? 2 : -r),
                        x+(dx<0 ? -2 : r),f.maxSection()-1,z+(dz<0 ? -2 : r))) mask |= bit;
            }
        }
        return mask;
    }
}

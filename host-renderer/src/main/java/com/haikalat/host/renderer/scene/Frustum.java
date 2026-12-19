package com.haikalat.host.renderer.scene;

import com.haikalat.host.renderer.api.input.FrameInput;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/** Conservative world boxes, with all subtraction performed before conversion to float. */
public final class Frustum {
    private final Matrix4f clip = new Matrix4f();
    private final FrustumIntersection intersection = new FrustumIntersection();
    private double x, y, z;
    private double sectionX, sectionY, sectionZ;

    public void update(FrameInput f) {
        x = f.x(); y = f.y(); z = f.z();
        intersection.set(clip.set(f.projection()).mul(f.view()));
        sectionX = x; sectionY = y; sectionZ = z;
        // Back the terrain volume up until the camera's 8-block cell fits. Entity and particle
        // tests continue to use the real eye. Bound the loop for custom or degenerate projections.
        double ax = Math.floor(x/8)*8, ay = Math.floor(y/8)*8, az = Math.floor(z/8)*8;
        double bx = Math.ceil(x/8)*8, by = Math.ceil(y/8)*8, bz = Math.ceil(z/8)*8;
        for (int i=0; i<32; i++) {
            if (intersection.intersectAab((float)(ax-sectionX),(float)(ay-sectionY),(float)(az-sectionZ),
                    (float)(bx-sectionX),(float)(by-sectionY),(float)(bz-sectionZ)) == FrustumIntersection.INSIDE) return;
            sectionX -= clip.m02()*4;
            sectionY -= clip.m12()*4;
            sectionZ -= clip.m22()*4;
        }
        sectionX = x; sectionY = y; sectionZ = z;
    }

    public boolean section(int sx,int sy,int sz) {
        double a=sx*16-sectionX, b=sy*16-sectionY, c=sz*16-sectionZ;
        return intersection.testAab((float)a,(float)b,(float)c,(float)(a+16),(float)(b+16),(float)(c+16));
    }

    /** Inclusive range of section coordinates, using exactly the terrain eye. */
    public boolean sections(int x0, int y0, int z0, int x1, int y1, int z1) {
        float a=(float)(x0*16.0-sectionX), b=(float)(z0*16.0-sectionZ);
        float c=(float)(x1*16.0-sectionX+16), d=(float)(z1*16.0-sectionZ+16);
        // Different planes may reject the top and bottom of a tall column.
        for (int y=y0; y<=y1; y++) {
            double bottom=y*16.0-sectionY;
            if (intersection.testAab(a,(float)bottom,b,c,(float)(bottom+16),d)) return true;
        }
        return false;
    }

    public boolean visible(double x0, double y0, double z0, double x1, double y1, double z1) {
        return intersection.testAab((float)(x0 - x), (float)(y0 - y), (float)(z0 - z),
                (float)(x1 - x), (float)(y1 - y), (float)(z1 - z));
    }

    /** A bounded change of the six normalized planes can only affect sections near the boundary.
     * Always compare to the original anchor, never accumulate per-frame tolerances. */
    public static final class Window {
        private static final float ANGLE = 1f / 32;
        private final Vector4f[] planes = new Vector4f[6];
        private final Vector4f current = new Vector4f();
        private double x, y, z;
        private boolean finite;

        public Window() {
            for (int i = 0; i < planes.length; i++) planes[i] = new Vector4f();
        }

        public void anchor(Frustum f) {
            x = f.sectionX;
            y = f.sectionY;
            z = f.sectionZ;
            finite = true;
            for (int i = 0; i < planes.length; i++) finite &= f.clip.frustumPlane(i, planes[i]).isFinite();
        }

        public boolean covers(Frustum f) {
            if (!finite || Math.abs(f.sectionX-x) + Math.abs(f.sectionY-y) + Math.abs(f.sectionZ-z) > 1) return false;
            for (int i = 0; i < planes.length; i++) {
                var p = planes[i];
                var q = f.clip.frustumPlane(i, current);
                if (!q.isFinite() || Math.abs(q.x-p.x) > ANGLE || Math.abs(q.y-p.y) > ANGLE
                        || Math.abs(q.z-p.z) > ANGLE || Math.abs(q.w-p.w) > .5f) return false;
            }
            return true;
        }

        public boolean nearEdge(int sx, int sy, int sz) {
            if (!finite) return true;
            double a = sx*16+8-x, b = sy*16+8-y, c = sz*16+8-z;
            // For any corner, |delta n dot corner| <= max|delta n| * max L1(corner).
            // Include translation (1), plane offset (.5) and a round-off guard.
            double bound = (Math.abs(a) + Math.abs(b) + Math.abs(c) + 24) * (ANGLE + .00001) + 2;
            boolean edge = false;
            for (var p : planes) {
                double max = a*p.x + b*p.y + c*p.z + p.w + 8*(Math.abs(p.x)+Math.abs(p.y)+Math.abs(p.z));
                if (max < -bound) return false;
                if (max <= bound) edge = true;
            }
            return edge;
        }
    }
}

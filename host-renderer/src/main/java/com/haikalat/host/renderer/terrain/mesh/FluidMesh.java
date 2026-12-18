package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.scene.GameAngles;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.SectionInput.Fluid;
import com.haikalat.host.renderer.api.input.SectionInput.Snapshot;
import com.haikalat.host.renderer.api.input.SectionInput.VertexSink;
import com.haikalat.host.renderer.scene.Color;

/** Four top heights are shared by the surface and side walls. */
final class FluidMesh {
    private static final float EPSILON = .001f;
    private static final int[] X = {0,0,1,1}, Z = {0,1,1,0};
    private static final Face[] WALLS = {Face.WEST, Face.SOUTH, Face.EAST, Face.NORTH};
    private final float[] heights = new float[4];

    void emit(Fluid f, Snapshot s, int i, int x, int y, int z, VertexSink sink) {
        if (f.faces() == 0) return;
        int light = light(s,i);
        float base = (f.faces() & Face.DOWN.bit) == 0 ? 0 : EPSILON;
        boolean top = (f.faces() & Face.UP.bit) != 0;
        for (int n = 0; n < 4; n++) {
            heights[n] = corner(s,i,f.id(), X[n] == 0 ? -1 : 1, Z[n] == 0 ? -Cell.STEP_Z : Cell.STEP_Z)
                    - (top ? EPSILON : 0);
        }
        if (top) {
            boolean still = f.flowX() == 0 && f.flowZ() == 0;
            Sprite icon = still ? f.still() : f.flowing();
            float angle = still ? 0 : (float)Math.atan2(f.flowZ(), f.flowX()) - (float)(Math.PI / 2);
            float a = still ? .5f : GameAngles.cos(angle)*.25f;
            float b = still ? 0 : GameAngles.sin(angle)*.25f;
            for (int v = 0; v < (f.backFace() ? 8 : 4); v++) {
                int k = (v < 4 ? v : 8-v) & 3;
                float du = X[k] * 2 - 1, dv = Z[k] * 2 - 1;
                float u = .5f + (a*du + b*dv) * (1-f.shrink());
                float t = .5f + (a*dv - b*du) * (1-f.shrink());
                sink.vertex(f.layer(), x+X[k],y+heights[k],z+Z[k], Color.shade(f.rgba(), s.shade(Face.UP)),
                        icon.u(u),icon.v(t),light);
            }
        }
        if (base > 0) {
            int color = Color.shade(f.rgba(), s.shade(Face.DOWN));
            int bottom = light(s, i - Cell.STEP_Y);
            for (int k = 0; k < 4; k++) {
                sink.vertex(f.layer(),x+X[k],y+base,z+1-Z[k],color,f.still().u(X[k]),f.still().v(Z[k]),bottom);
            }
        }
        for (int n = 0; n < 4; n++) {
            Face face = WALLS[n];
            if ((f.faces() & face.bit) == 0) continue;
            boolean overlay = f.overlay() != null && (f.overlays() & face.bit) != 0;
            Sprite icon = overlay ? f.overlay() : f.flowing();
            int tint = Color.shade(f.rgba(),s.shade(Face.UP)*s.shade(face));
            for (int v = 0; v < (overlay ? 4 : 8); v++) {
                int j = v < 4 ? v : 7-v;
                boolean upper = j == 0 || j == 3;
                int k = j < 2 ? n : (n+1)&3;
                float height = upper ? heights[k] : base;
                sink.vertex(f.layer(), x+X[k]-face.x*EPSILON,y+height,z+Z[k]-face.z*EPSILON,tint,
                        icon.u(j<2?0:.5f),icon.v(upper?(1-height)*.5f:.5f),light);
            }
        }
    }

    private static int light(Snapshot s, int i) { return Lighting.max(s.light(i),s.light(i+Cell.STEP_Y)); }

    private static float corner(Snapshot s, int i, int id, int dx, int dz) {
        float c = s.fluidHeight(i,id);
        if (c >= 1) return 1;
        float a = s.fluidHeight(i+dx,id), b = s.fluidHeight(i+dz,id);
        if (a >= 1 || b >= 1) return 1;
        float d = a > 0 || b > 0 ? s.fluidHeight(i+dx+dz,id) : -1;
        if (d >= 1) return 1;
        int ca = weight(a), cb = weight(b), cc = weight(c), cd = weight(d);
        return (d*cd+c*cc+a*ca+b*cb) / Math.max(1,ca+cb+cc+cd);
    }

    private static int weight(float h) { return h < 0 ? 0 : h >= .8f ? 10 : 1; }
}

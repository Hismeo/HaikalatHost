package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.SectionInput.Snapshot;

/** Per-face corner lighting. Partial quads interpolate four corners in face-local coordinates. */
final class Lighting {
    private final float[] shade = new float[4];
    private final int[] light = new int[4];
    private final float[] projectedShade = new float[4];
    private final int[] projectedLight = new int[4];
    private final Edge left = new Edge(), right = new Edge(), bottom = new Edge(), top = new Edge();
    private int sampledCell = -1;
    private Face sampledNormal;
    private boolean sampledOuter, sampledSmooth;

    void reset() { sampledCell = -1; }

    void sample(Snapshot s, int cell, Face normal, boolean outer, boolean smooth) {
        if (cell == sampledCell && normal == sampledNormal && outer == sampledOuter && smooth == sampledSmooth) return;
        sampledCell = cell;
        sampledNormal = normal;
        sampledOuter = outer;
        sampledSmooth = smooth;
        int neighbor = cell + normal.step;
        int plane = outer ? neighbor : cell;
        if (!smooth) {
            light[0] = s.flatLight(cell,plane);
            shade[0] = 1;
            return;
        }
        int baseLight = s.light(outer || (s.meshFlags(neighbor) & Cell.SOLID) == 0 ? neighbor : cell);
        int axisA = normal.x == 0 ? Cell.STEP_X : Cell.STEP_Z;
        int axisB = normal.y == 0 ? Cell.STEP_Y : Cell.STEP_Z;
        float center = s.ambient(plane);
        left.read(s, plane-axisA);
        right.read(s, plane+axisA);
        bottom.read(s, plane-axisB);
        top.read(s, plane+axisB);
        corner(0, s, left, bottom, plane, center, baseLight);
        corner(1, s, right, bottom, plane, center, baseLight);
        corner(2, s, left, top, plane, center, baseLight);
        corner(3, s, right, top, plane, center, baseLight);
    }

    private void corner(int i, Snapshot s, Edge a, Edge b, int plane, float center, int baseLight) {
        float ambient;
        int illumination;
        if (a.blocks && b.blocks) {
            // Model adjacency is ordered along Y on north, west and east. UV axes alone lose this distinction.
            Edge fallback;
            if (s.firstEdgeFallback()) {
                fallback = switch (sampledNormal) {
                    case NORTH, WEST -> top;
                    case EAST -> bottom;
                    case UP -> right;
                    case SOUTH, DOWN -> left;
                };
            } else fallback = sampledNormal.x != 0 || sampledNormal == Face.NORTH ? b : a;
            ambient = fallback.ambient;
            illumination = fallback.light;
        } else {
            int diagonal = a.cell + b.cell - plane;
            ambient = s.ambient(diagonal);
            illumination = s.light(diagonal);
        }
        shade[i] = (a.ambient + b.ambient + ambient + center) * .25f;
        light[i] = average(a.light, b.light, illumination, baseLight);
    }

    private static final class Edge {
        int cell, light;
        float ambient;
        boolean blocks;

        void read(Snapshot s, int cell) {
            this.cell = cell;
            blocks = (s.flags(cell) & Cell.BLOCKS_LIGHT) != 0;
            ambient = s.ambient(cell);
            light = s.light(cell);
        }
    }

    private static int average(int a, int b, int c, int base) {
        return ((a == 0 ? base : a) + (b == 0 ? base : b) + (c == 0 ? base : c) + base) >> 2 & 0xff00ff;
    }

    static int max(int a, int b) {
        return Math.max(a & 0xffff, b & 0xffff) | Math.max(a & 0xff0000, b & 0xff0000);
    }

    float brightness(int corner) { return shade[corner]; }
    int light(int corner) { return light[corner]; }

    /** The baked vertex order refers to corners of the projected bounding
     * rectangle. On a rotated block a vertex need not lie at that corner.
     * Preserve the face's addition order for packed light and color truncation. */
    boolean project(Face face,int[] raw) {
        int a=face.x==0 ? 0 : 2, b=face.y==0 ? 1 : 2;
        float minU=Float.POSITIVE_INFINITY,minV=Float.POSITIVE_INFINITY;
        float maxU=Float.NEGATIVE_INFINITY,maxV=Float.NEGATIVE_INFINITY;
        for (int base=0;base<32;base+=8) {
            float u=Float.intBitsToFloat(raw[base+a]),v=Float.intBitsToFloat(raw[base+b]);
            minU=Math.min(minU,u);
            maxU=Math.max(maxU,u);
            minV=Math.min(minV,v);
            maxV=Math.max(maxV,v);
        }
        if (minU<.0001f && minV<.0001f && maxU>.9999f && maxV>.9999f) return false;
        switch (face) {
            case DOWN, SOUTH -> project(minU,maxU,minV,maxV,2,0,1,3,0);
            case UP -> project(minU,maxU,minV,maxV,3,1,0,2,2);
            case NORTH -> project(minU,maxU,minV,maxV,2,3,1,0,3);
            case WEST -> project(minU,maxU,minV,maxV,3,2,0,1,3);
            case EAST -> project(minU,maxU,minV,maxV,1,0,2,3,1);
        }
        return true;
    }

    private void project(float lowU,float highU,float lowV,float highV,int a,int b,int c,int d,int first) {
        for (int i=0;i<4;i++) {
            int corner=switch (i) { case 0 -> a; case 1 -> b; case 2 -> c; default -> d; };
            float u=(corner&1)==0 ? lowU : highU;
            float v=(corner&2)==0 ? lowV : highV;
            float wa=weight(a,u,v), wb=weight(b,u,v), wc=weight(c,u,v), wd=weight(d,u,v);
            int vertex=(first+i)&3;
            projectedShade[vertex]=shade[a]*wa+shade[b]*wb+shade[c]*wc+shade[d]*wd;
            int sky=(int)((light[a]>>>16)*wa+(light[b]>>>16)*wb+(light[c]>>>16)*wc+(light[d]>>>16)*wd);
            int block=(int)((light[a]&255)*wa+(light[b]&255)*wb+(light[c]&255)*wc+(light[d]&255)*wd);
            projectedLight[vertex]=((sky&255)<<16)|(block&255);
        }
    }

    private static float weight(int corner,float u,float v) {
        return ((corner&1)==0 ? 1-u : u)*((corner&2)==0 ? 1-v : v);
    }

    float projectedShade(int vertex) { return projectedShade[vertex]; }
    int projectedLight(int vertex) { return projectedLight[vertex]; }

    float brightness(float u, float v) {
        if (u == (int)u && v == (int)v) return shade[(int)u + 2*(int)v];
        float low = shade[0] + u * (shade[1] - shade[0]);
        return low + v * (shade[2] + u * (shade[3] - shade[2]) - low);
    }

    int light(float u, float v) {
        if (u == (int)u && v == (int)v) return light[(int)u + 2*(int)v];
        float a = (1-u)*(1-v), b = u*(1-v), c = (1-u)*v, d = u*v;
        int block = (int)((light[0]&255)*a + (light[1]&255)*b + (light[2]&255)*c + (light[3]&255)*d);
        int sky = (int)((light[0]>>16)*a + (light[1]>>16)*b + (light[2]>>16)*c + (light[3]>>16)*d);
        return block | sky << 16;
    }
}

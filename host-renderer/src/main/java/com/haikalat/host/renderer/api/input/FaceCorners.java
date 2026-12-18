package com.haikalat.host.renderer.api.input;

import com.haikalat.host.renderer.api.input.Cell.Face;

/** Recognizes immutable baked unit faces. Two bits per vertex select its AO
 * corner in the face plane. Rotations, mirrored UVs and winding stay intact. */
public final class FaceCorners {
    public static final int GENERAL=-1;
    private static final int ONE=Float.floatToRawIntBits(1f);

    public static int order(Face normal,int[] words) {
        if (words.length!=32) return GENERAL;
        int plane=normal.x!=0 ? 0 : normal.y!=0 ? 1 : 2;
        int depth=(normal.ordinal()&1)==0 ? 0 : ONE;
        int u=normal.x==0 ? 0 : 2;
        int v=normal.y==0 ? 1 : 2;
        int seen=0,order=0;
        for (int vertex=0;vertex<4;vertex++) {
            int base=vertex*8;
            if (words[base+plane]!=depth || words[base+3]!=-1 || words[base+6]!=0) return GENERAL;
            int s=words[base+u],t=words[base+v];
            if (s!=0 && s!=ONE || t!=0 && t!=ONE) return GENERAL;
            int corner=(s==ONE?1:0) | (t==ONE?2:0);
            seen|=1<<corner;
            order|=corner<<(vertex*2);
        }
        return seen==15 ? order : GENERAL;
    }

    private FaceCorners() {}
}

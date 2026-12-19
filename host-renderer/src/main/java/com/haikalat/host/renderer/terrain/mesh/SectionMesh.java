package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import java.util.Arrays;

/**
 * Local coordinates. A nonzero draw count marks either a compact layer with a position tail
 * or a borrowed ordinary array whose valid prefix ends after the last quad.
 */
public record SectionMesh(int[][] layers, long connectivity, long[] local, long[] global, int bytes,
                          int compactMask, Bounds bounds, int[] drawCounts, Partition partition) {
    /** The main layers carry replaceable ranges, including ordered cutouts. A null interior
     * inside a partition reuses the resident interior from the previous publication. */
    public record Partition(SectionMesh interior, int[] waterBefore, boolean unchanged) {
        public Partition(SectionMesh interior, int[] waterBefore) { this(interior,waterBefore,false); }
    }

    public boolean unchanged() { return partition != null && partition.unchanged; }

    public SectionMesh(int[][] layers, long connectivity, long[] local, long[] global, int bytes,
                       int compactMask, Bounds bounds, int[] drawCounts) {
        this(layers, connectivity, local, global, bytes, compactMask, bounds, drawCounts, null);
    }

    public SectionMesh(int[][] layers, long connectivity, long[] local, long[] global, int bytes,
                       int compactMask, Bounds bounds) {
        this(layers, connectivity, local, global, bytes, compactMask, bounds, null);
    }

    public SectionMesh(int[][] layers, long connectivity, long[] local, long[] global, int bytes) {
        this(layers, connectivity, local, global, bytes, 0, null);
    }

    public boolean compact(int layer) { return (compactMask & 1<<layer) != 0; }
    public int quads(int layer) {
        return drawCounts != null && drawCounts[layer] != 0 ? drawCounts[layer] : reservedQuads(layer);
    }

    /** Tail position records consume page space but must never become draw or culling input. */
    public int reservedQuads(int layer) {
        if (!compact(layer) && drawCounts != null && drawCounts[layer] != 0) return drawCounts[layer];
        return layers[layer].length / (4 * (compact(layer) ? CompactVertices.WORDS : WORDS));
    }

    /** Generated on the mesh worker, before any packed conversion, only for frustum compute. */
    public static final class Bounds {
        public float minX = Float.POSITIVE_INFINITY, minY = minX, minZ = minX;
        public float maxX = Float.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;

        public void include(int[] data, int length) {
            for (int p=0; p<length; p+=WORDS) {
                float x=Float.intBitsToFloat(data[p]), y=Float.intBitsToFloat(data[p+1]), z=Float.intBitsToFloat(data[p+2]);
                minX=Math.min(minX,x); minY=Math.min(minY,y); minZ=Math.min(minZ,z);
                maxX=Math.max(maxX,x); maxY=Math.max(maxY,y); maxZ=Math.max(maxZ,z);
            }
        }
    }

    public static final int WORDS = 7;
    public static final long OPEN = (1L << 36) - 1;
    public static final int FLOOD_THRESHOLD = 16*16;
    public static final long[] NO_ENTITIES = new long[0];
    public static final int[] NO_VERTICES = new int[0];
    public static final SectionMesh EMPTY;
    static {
        int[][] layers = new int[Layer.COUNT][];
        Arrays.fill(layers, NO_VERTICES);
        EMPTY = new SectionMesh(layers, OPEN, NO_ENTITIES, NO_ENTITIES, 0);
    }
}

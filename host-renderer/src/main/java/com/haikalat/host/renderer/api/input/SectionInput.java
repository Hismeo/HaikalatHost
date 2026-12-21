package com.haikalat.host.renderer.api.input;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.input.Cell.Face;

/** The client owns capture. Each snapshot has a single worker and a bounded lifetime. */
public interface SectionInput {
    enum Change { LOAD, UNLOAD, DIRTY, URGENT, LIGHT, VISIBILITY }

    /** Optional guarantee for incremental camera movement. Within the intersection of
     * two windows from the same storage, changes arrive through LOAD / UNLOAD.
     * Use a fresh opaque token for storage replacement, never a game object. */
    record ColumnWindow(int x, int z, int radius, Storage storage) {
        public static final class Storage {}
        public boolean covers(int cx, int cz, int extent) {
            int room = radius - extent;
            return Math.abs(x-cx) <= room && Math.abs(z-cz) <= room;
        }
    }
    default ColumnWindow columnWindow() { return null; }

    boolean loaded(int x, int z);
    /** A set bit means the cells in this section are known to be air. Geometry extensions are still gathered. */
    default long knownAir(int x, int z, int bottom, int count) { return 0; }
    /** A newly admitted snapshot can unblock traversal before the mesh is uploaded.
     * Never infer connectivity for nonempty sections outside the selected view. */
    default boolean openAtCapture(int x, int y, int z, int solidThreshold) { return false; }
    /** True only for an empty, present section whose geometry dispatch completed
     * without listeners. Any unknown source must keep the regular capture path. */
    default boolean finishAir(int x,int y,int z) { return false; }
    boolean lightReady(int x, int y, int z);
    void beginCapture();
    /** A synchronous game callback changed this column during capture. Keep issued snapshots immutable. */
    default void invalidateColumn(int x, int z) {}
    /** Null means no blocks and no extra geometry. Gather extensions before deciding. */
    Snapshot capture(int x, int y, int z);
    /** Optional faster capture for a player change. It must expose the same geometry inputs. */
    default Snapshot captureEdit(int x,int y,int z) { return capture(x,y,z); }
    void endCapture();

    interface Snapshot {
        /** Detach worker storage on success, cancellation or failure. Never retains a worker's scratch arrays. */
        default void afterBuild() {}
        int flags(int cell);
        /** Occlusion and model bits only. A source can defer BLOCKS_LIGHT until an AO edge is sampled. */
        default int meshFlags(int cell) { return flags(cell); }
        /** Optional borrowed Cell.COUNT array from palette decoding. Negative entries
         * still require meshFlags(cell), for example a position-dependent shape. */
        default int[] decodedFlags() { return null; }
        int light(int cell);
        /** Flat shading uses the rendered block's emission at the sample location. */
        default int flatLight(int rendered, int sample) { return light(sample); }
        /** Older assets use the first edge of a face for every occluded diagonal. */
        default boolean firstEdgeFallback() { return false; }
        float ambient(int cell);
        float shade(Face direction);
        boolean globalEntity(int cell);
        void quads(int cell, int candidateFaces, ModelSink output);
        /** Returns -1 for a blocking block, 0 for open space or the surface height in [0,1]. */
        float fluidHeight(int cell, int fluidId);
        Fluid fluid(int cell, VertexSink special);
        void extras(VertexSink output);
    }

    /** A quad borrows 4 vertices in tightly defined 8-word position/color/UV/light/normal format. */
    interface ModelSink {
        default void quad(Layer layer, Face normal, int[] words, int tint, float shade, boolean smooth,
                          float offsetX, float offsetY, float offsetZ) {
            quad(layer,normal,words,tint,shade,smooth,offsetX,offsetY,offsetZ,null);
        }
        /** Prevalidated unoffset unit face. Order is the result of FaceCorners.order. */
        default void cube(Layer layer, Face normal, int[] words, int tint, float shade, boolean smooth,
                          Face group, int order) {
            quad(layer,normal,words,tint,shade,smooth,0,0,0,group);
        }
        /** Directional model groups sample the adjoining block even for a recessed flat quad. */
        void quad(Layer layer, Face normal, int[] words, int tint, float shade, boolean smooth,
                  float offsetX, float offsetY, float offsetZ, Face group);
    }

    interface VertexSink {
        void vertex(Layer layer, float x, float y, float z, int rgba, float u, float v, int light);
    }

    record Fluid(int id, Layer layer, int rgba, int faces, int overlays, Sprite still, Sprite flowing, Sprite overlay,
                 float shrink, float flowX, float flowZ, boolean backFace) {}
}

package com.haikalat.host.renderer.terrain.upload;

import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.upload.TerrainArena.Slice;

/** A flush completes all outstanding transfers before their publication. */
public interface SectionUploader {
    Slice upload(SectionMesh mesh, Slice previous, float x, float y, float z);
    default Slice uploadEdit(SectionMesh mesh, Slice previous, float x, float y, float z) {
        return upload(mesh,previous,x,y,z);
    }
    void flush();
    /** Drop pending staging bytes after an aborted batch. Allocated slices retire separately. */
    void discardPending();
    void retire(Slice mesh);
}

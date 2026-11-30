package com.haikalat.host.client;

import com.mojang.blaze3d.vertex.MeshData;

import javax.annotation.Nullable;

/** Internal section-buffer hooks; other VertexBuffer uses stay on the original path. */
public interface TerrainVertexBufferAccess {
    boolean haikalathost$recordTerrain(float x, float y, float z);

    void haikalathost$forgetTerrain();

    void haikalathost$markSectionBuffer();

    /** Enters a queued upload (null is an index-only resort), returning the previous scope. */
    int haikalathost$enterSectionUpload(@Nullable MeshData mesh);

    void haikalathost$leaveSectionUpload(int previous);

    boolean haikalathost$directSectionUpload();
}

package com.haikalat.host.renderer.api.output;

/** Byte counts cover allocated terrain pages, including ranges still waiting for the GPU.
 * Transfers and fence counts are cumulative for the lifetime of a renderer. */
public record TerrainStorage(long vertexStorage, long vertexLive, long indexStorage, long indexLive,
                             long vertexUploads, long indexUploads, long vertexWrites, long indexWrites,
                             long fenceIssued, long fenceComplete, int retiringBatches,
                             long draws, long groups, long submissions, long callbacks, long handoffs) {
    public TerrainStorage {
        if (vertexLive < 0 || vertexLive > vertexStorage || indexLive < 0 || indexLive > indexStorage
                || fenceComplete > fenceIssued || retiringBatches < 0) {
            throw new IllegalArgumentException("Inconsistent terrain storage");
        }
    }
}

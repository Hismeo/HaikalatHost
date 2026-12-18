package com.haikalat.host.minecraft.lifecycle;

import com.haikalat.host.renderer.api.HostRenderer;
import com.mojang.logging.LogUtils;

/** The legacy layer renderer used a different set of unrelated buffer and submission counters. */
final class TerrainMonitor {
    private long lastSample;

    void sample(HostRenderer engine) {
        long now = System.currentTimeMillis();
        if (now - lastSample < 1000) return;
        lastSample = now;
        var s = engine.storage();
        System.out.println("TERRAIN_STORAGE " + now + " worldStorage=1"
                + " vStorage=" + s.vertexStorage() + " vLive=" + s.vertexLive()
                + " iStorage=" + s.indexStorage() + " iLive=" + s.indexLive()
                + " vertexUploadBytes=" + s.vertexUploads() + " indexUploadBytes=" + s.indexUploads()
                + " uploadBytes=" + (s.vertexUploads() + s.indexUploads())
                + " vertexWrites=" + s.vertexWrites() + " indexWrites=" + s.indexWrites()
                + " fenceIssued=" + s.fenceIssued() + " fenceComplete=" + s.fenceComplete()
                + " retiringBatches=" + s.retiringBatches() + " nativeDraws=" + s.draws()
                + " groups=" + s.groups() + " submissions=" + s.submissions()
                + " callbacks=" + s.callbacks() + " worldHandoffs=" + s.handoffs());
    }

    void drained(HostRenderer engine, long elapsed) {
        var s = engine.storage();
        LogUtils.getLogger().info("Haikalat terrain drained: fence_issued={} fence_complete={} teardown_ns={}",
                s.fenceIssued(),s.fenceComplete(),elapsed);
        lastSample = 0;
    }
}

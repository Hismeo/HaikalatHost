package com.haikalat.check.performance;

import com.haikalat.check.performance.mixin.FrustumAccessor;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Properties;

/** Record stock graph input order and individual visibility decisions, never game objects. */
public final class FrustumCapture {
    private static final int VIEWS = 32;
    private final float[] matrix = new float[16];
    private final ByteBuffer data = ByteBuffer.allocate(32 << 20).putInt(0x48465231).putInt(VIEWS);
    private long next;
    private int count, sizePosition, views;

    public boolean begin(Frustum frustum) {
        long now = System.nanoTime();
        if (views == VIEWS || now < next) return false;
        next = now + 100_000_000L;
        var view = (FrustumAccessor) frustum;
        data.putDouble(view.hostperf$x()).putDouble(view.hostperf$y()).putDouble(view.hostperf$z());
        for (float n : view.hostperf$matrix().get(matrix)) data.putFloat(n);
        sizePosition = data.position();
        data.putInt(0);
        count = 0;
        return true;
    }

    public void observe(AABB box, boolean visible) {
        int x = (int) box.minX, y = (int) box.minY, z = (int) box.minZ;
        if (x != box.minX || y != box.minY || z != box.minZ
                || box.maxX != x + 16 || box.maxY != y + 16 || box.maxZ != z + 16) {
            throw new IllegalStateException("Non-stock section bounds " + box);
        }
        data.putInt(x).putInt(y).putInt(z).put((byte) (visible ? 1 : 0));
        count++;
    }

    public void end() {
        if (count == 0) throw new IllegalStateException("Empty culling graph");
        data.putInt(sizePosition, count);
        views++;
    }

    void save(Properties info) throws IOException {
        if (views != VIEWS) throw new IllegalStateException("Incomplete frustum capture: " + views);
        try (var stream = new FileOutputStream(Path.of("frustum.bin").toFile())) {
            stream.write(data.array(), 0, data.position());
        }
        info.setProperty("turn.captured_views", Integer.toString(views));
    }
}

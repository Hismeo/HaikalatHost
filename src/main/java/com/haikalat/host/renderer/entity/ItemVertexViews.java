package com.haikalat.host.renderer.entity;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** One flat-lit quad. Every lighting and normal callback still gets a complete 32-byte BLOCK vertex. */
public final class ItemVertexViews {
    private final ByteBuffer[] records = new ByteBuffer[4];
    private final IntBuffer words;

    public ItemVertexViews() {
        var data = ByteBuffer.allocateDirect(128).order(ByteOrder.nativeOrder());
        words = data.asIntBuffer();
        for (int i = 0; i < records.length; i++) records[i] = data.slice(i * 32, 32).order(ByteOrder.nativeOrder());
    }

    public void load(int[] vertices) {
        words.put(0, vertices, 0, 32);
    }

    public ByteBuffer record(int index) {
        return records[index].clear().order(ByteOrder.nativeOrder());
    }

    /** Preserve the two alpha roundings in NeoForge's flat lighting overload, including non-white vertices. */
    public static int tint(int abgr, float red, float green, float blue, float alpha) {
        int a = (int) (alpha * (abgr >>> 24) / 255.0F * 255.0F);
        return a << 24 | (int) ((abgr & 255) * red) << 16 | (int) ((abgr >>> 8 & 255) * green) << 8
                | (int) ((abgr >>> 16 & 255) * blue);
    }
}

package com.haikalat.host.renderer.entity;

import org.junit.jupiter.api.Test;

import java.nio.ByteOrder;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class ItemVertexViewsTest {
    @Test
    void loadRefreshesEveryWordAndResetsAllViewsAfterCallbacks() {
        var views = new ItemVertexViews();
        var source = new int[32];
        var random = new SplittableRandom(817);
        for (int i = 0; i < 8; i++) {
            for (int word = 0; word < source.length; word++) source[word] = random.nextInt();
            views.load(source);
            for (int v = 0; v < 4; v++) {
                var b = views.record(v);
                assertTrue(b.isDirect());
                assertEquals(ByteOrder.nativeOrder(), b.order());
                assertEquals(32, b.remaining());
                assertEquals(32, b.capacity());
                for (int word = 0; word < 8; word++) assertEquals(source[v * 8 + word], b.getInt());
                b.clear().order(ByteOrder.BIG_ENDIAN).putInt(0x1020).limit(7);
            }
        }
        assertThrows(IndexOutOfBoundsException.class, () -> views.load(new int[31]));
    }

    @Test
    void neoForgeChannelMathIncludesBothAlphaRoundings() {
        for (int a = 0; a <= 255; a++) for (int mask = 0; mask <= 255; mask++) {
            float alpha = mask / 255f;
            int expected = (int) (alpha * a / 255f * 255) << 24 | (int) (197 * .55f) << 16
                    | (int) (21 * .3333f) << 8 | 242;
            assertEquals(expected, ItemVertexViews.tint(a << 24 | 0xf215c5, .55f, .3333f, 1, alpha));
        }
    }
}

package com.haikalat.host.renderer.terrain.mesh;

import java.nio.ByteOrder;

import static java.lang.Float.floatToFloat16;
import static java.lang.Float.intBitsToFloat;

/** Fixed terrain layers use half positions only when exact. Outliers keep their original
 * xyz at the end of the same allocation. Relative offsets survive page relocation. */
public final class CompactVertices {
    public static final int WORDS = 5;
    private static final int QUAD = WORDS * 4;
    // Four non-sorted layers together must fit in one GL 4.6 minimum-sized SSBO (128 MiB).
    private static final int MAX_LAYER_WORDS = (128 << 20) / (4 * Integer.BYTES);
    private static final int ESCAPE = 0xfbff; // -65504 as a half, outside the normal packed light range
    private CompactVertices() {}

    static int[] pack(int[] input, int length) {
        if (ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN || length > MAX_LAYER_WORDS * 7 / 5) return null;
        int outliers = 0;
        for (int p = 0; p < length; p += SectionMesh.WORDS) {
            int light = input[p+6];
            if ((light & 0xff00ff00) != 0 || light == 0x00fb00ff) return null;
            if (!direct(input,p)) {
                if (!finite(input[p]) || !finite(input[p+1]) || !finite(input[p+2])) return null;
                outliers++;
            }
        }
        int tail = length / SectionMesh.WORDS * WORDS;
        int size = tail + (outliers * 3 + QUAD - 1) / QUAD * QUAD;
        if (size >= length || size > MAX_LAYER_WORDS) return null;
        int[] data = new int[size];
        for (int p = 0, i = 0; p < length; p += SectionMesh.WORDS, i += WORDS) {
            int light = input[p+6];
            if (outliers == 0 || direct(input,p)) {
                data[i] = (floatToFloat16(intBitsToFloat(input[p])) & 0xffff)
                        | floatToFloat16(intBitsToFloat(input[p+1])) << 16;
                data[i+1] = (floatToFloat16(intBitsToFloat(input[p+2])) & 0xffff)
                        | ((light & 255) << 16) | ((light & 0xff0000) << 8);
            } else {
                data[i] = tail - i;
                data[i+1] = (ESCAPE << 16) | (light & 255) | ((light >>> 8) & 0xff00);
                data[tail++] = input[p];
                data[tail++] = input[p+1];
                data[tail++] = input[p+2];
            }
            data[i+2] = input[p+3];
            data[i+3] = input[p+4];
            data[i+4] = input[p+5];
        }
        return data;
    }

    private static boolean direct(int[] data, int p) {
        int x = data[p], y = data[p+1], z = data[p+2];
        return ((x | y | z) & 0x1fff) == 0 && exact(x) && exact(y) && exact(z);
    }

    private static boolean finite(int bits) { return (bits & 0x7f800000) != 0x7f800000; }

    // Dropped mantissa bits have already been checked. Stay in the half normal range or signed zero.
    private static boolean exact(int bits) {
        int magnitude=bits&0x7fffffff;
        return magnitude==0 || (magnitude>=0x38800000 && magnitude<0x47800000);
    }
}

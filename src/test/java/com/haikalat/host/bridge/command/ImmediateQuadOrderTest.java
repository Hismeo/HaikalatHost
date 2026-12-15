package com.haikalat.host.bridge.command;

import com.mojang.blaze3d.vertex.VertexSorting;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ImmediateQuadOrderTest {
    @Test
    void previousOrderIsOnlyReusedAfterACompleteStableProofWithCurrentKeys() {
        float[] input = {4, 1, 3, 2, -0f, 0f, Float.NaN, Float.NaN, Float.NEGATIVE_INFINITY, 999};
        int[] prior = {6, 7, 0, 2, 3, 1, 5, 4, 8};
        assertTrue(QuadPermutation.stillOrdered(input, prior));
        input[0] = 9;
        input[1] = 1.5f;
        assertTrue(QuadPermutation.stillOrdered(input, prior));
        input[1] = 2; // 1 must now come before 3
        assertFalse(QuadPermutation.stillOrdered(input, prior));
        input[1] = 1;
        for (int invalid : new int[]{-1, 9, 4, 7, 0}) {
            prior[8] = invalid;
            assertFalse(QuadPermutation.stillOrdered(input, prior));
        }
        assertFalse(QuadPermutation.stillOrdered(input, new int[9]));
    }

    @Test
    void slowlyChangingBatchesAndAbruptCutsMatchTheStableReference() {
        var random = new SplittableRandom(214);
        var sorter = new QuadPermutation();
        for (int n : new int[]{5, 255, 256, 257, 2816}) {
            float[] keys = new float[n + 13];
            int[] order = new int[n];
            for (int f = 0; f < 40; f++) {
                for (int i = 0; i < n; i++) {
                    keys[i] = f % 7 == 0 ? random.nextInt(45) : keys[i] + 0.125f;
                }
                if (f % 5 == 0) keys[random.nextInt(n)] = Float.intBitsToFloat(random.nextInt());
                int[] reference = IntStream.range(0, n).boxed().sorted((a, b) -> Float.compare(keys[b], keys[a]))
                        .mapToInt(Integer::intValue).toArray();
                if (!QuadPermutation.stillOrdered(keys, order)) sorter.sort(keys, order);
                assertArrayEquals(reference, order);
            }
        }
    }

    @Test
    void exactLengthViewsSurviveAlternatingBatchesButAreEvictedAtTheStorageBound() {
        var scratch = new ImmediateQuadOrder();
        var input = ByteBuffer.allocate(16_384 * 4 * 16).order(ByteOrder.nativeOrder());
        var first = sort(scratch, input, 2816);
        for (int n : new int[]{8, 536, 1024, 24, 13}) sort(scratch, input, n);
        assertSame(first, sort(scratch, input, 2816));
        sort(scratch, input, 16_384);
        sort(scratch, input, 16_383);
        assertNotSame(first, sort(scratch, input, 2816));
    }

    private static int[] sort(ImmediateQuadOrder scratch, ByteBuffer input, int n) {
        assertTrue(scratch.begin(n, 16, VertexSorting.DISTANCE_TO_ORIGIN));
        input.limit(n * 4 * 16);
        var centers = scratch.unpack(input, n * 4, 16);
        assertEquals(n, centers.length);
        var result = scratch.sort(centers);
        assertEquals(n, result.length);
        assertEquals(n - 1, result[n - 1]);
        scratch.end();
        return result;
    }

    @Test
    void stableOrderHandlesAllFloatEncodingsAndSparseRadixPasses() {
        var random = new SplittableRandom(11);
        var sorter = new QuadPermutation();
        for (int n : new int[]{0, 1, 255, 256, 257, 2816, 16_384, 64, 1025}) {
            float[] values = new float[n + 19];
            int[] order = new int[n];
            for (int distribution = 0; distribution < 5; distribution++) {
                for (int i = 0; i < n; i++) {
                    values[i] = switch (distribution) {
                        case 0 -> Float.intBitsToFloat(random.nextInt());
                        case 1 -> Float.intBitsToFloat(0x3f800000 | random.nextInt(128));
                        case 2 -> (i & 1) == 0 ? -0f : 0f;
                        case 3 -> Float.intBitsToFloat(0xff800001 | random.nextInt(0x7fffff));
                        default -> -i;
                    };
                }
                var expected = IntStream.range(0, n).boxed().sorted((a, b) -> Float.compare(values[b], values[a]))
                        .mapToInt(Integer::intValue).toArray();
                sorter.sort(values, order);
                assertArrayEquals(expected, order);
            }
        }
    }

    @Test
    void matchesTheActualGameSortIncludingTiesSignedZeroAndExceptionalCoordinates() {
        var scratch = new ImmediateQuadOrder();
        var random = new SplittableRandom(300);
        for (var original : new VertexSorting[]{VertexSorting.DISTANCE_TO_ORIGIN, VertexSorting.ORTHOGRAPHIC_Z}) {
            for (int count : new int[]{2, 15, 16, 17, 256, 47, 16384, 47, 47}) {
                int stride = 16 + random.nextInt(6) * 4;
                var input = ByteBuffer.allocate(9 + stride * count * 4).order(ByteOrder.nativeOrder());
                input.position(9);
                var expected = new Vector3f[count];
                for (int i = 0; i < count; i++) {
                    var first = point(i, random);
                    var third = point(i, random);
                    write(input, input.position() + i * 4 * stride, first);
                    write(input, input.position() + (i * 4 + 2) * stride, third);
                    expected[i] = new Vector3f((first.x + third.x) / 2, (first.y + third.y) / 2, (first.z + third.z) / 2);
                }
                assertTrue(scratch.begin(count, stride, original));
                assertFalse(scratch.begin(8, 32, original)); // reentrant endBatch must fall back
                var actual = scratch.unpack(input, count * 4, stride);
                assertEquals(9, input.position());
                assertArrayEquals(expected, actual);
                assertArrayEquals(original.sort(expected), scratch.sort(actual));
                scratch.end();
            }
        }
    }

    private static void write(ByteBuffer heap, int at, Vector3f v) {
        // JOML's native vector writer requires a direct buffer.
        heap.putFloat(at, v.x).putFloat(at + 4, v.y).putFloat(at + 8, v.z);
    }

    @Test
    void rejectsCustomSortersLargeBatchesAndPartialByteWindows() {
        var scratch = new ImmediateQuadOrder();
        assertFalse(scratch.begin(32, 16, VertexSorting.byDistance(0, 0, 0)));
        assertFalse(scratch.begin(1, 16, VertexSorting.ORTHOGRAPHIC_Z));
        assertFalse(scratch.begin(16_385, 16, VertexSorting.DISTANCE_TO_ORIGIN));
        assertTrue(scratch.begin(2, 16, VertexSorting.ORTHOGRAPHIC_Z));
        assertNull(scratch.unpack(ByteBuffer.allocate(127), 8, 16));
        var foreign = new Vector3f[]{new Vector3f(1, 0, 2), new Vector3f(-1, 0, -3)};
        assertArrayEquals(VertexSorting.ORTHOGRAPHIC_Z.sort(foreign), scratch.sort(foreign));
        scratch.end();
    }

    private static Vector3f point(int index, SplittableRandom random) {
        return switch (index % 10) {
            case 0 -> new Vector3f(1, 0, -0.0F);
            case 1 -> new Vector3f(-1, 0, 0.0F);
            case 2 -> new Vector3f(0, Float.NaN, Float.POSITIVE_INFINITY);
            case 3 -> new Vector3f(-1, 0, Float.NaN);
            default -> new Vector3f(random.nextFloat(), random.nextFloat(), random.nextFloat());
        };
    }
}

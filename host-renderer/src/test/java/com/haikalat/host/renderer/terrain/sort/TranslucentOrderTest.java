package com.haikalat.host.renderer.terrain.sort;

import com.haikalat.host.renderer.scene.QuadPermutation;

import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TranslucentOrderTest {
    @Test void stationaryReorderAndUnalignedMovesDoNotTouchIndices() {
        var order=new TranslucentOrder(new int[4*7]);
        assertTrue(order.moved(-.25f,17,18));
        order.update(-.25f,17,18);
        assertFalse(order.moved(-.25f,17,18));
        assertFalse(order.moved(.125f,17,18));
        assertFalse(order.moved(-8,17,19));
        assertTrue(order.moved(.5f,17,20));
        assertTrue(order.moved(-17,17,18));
        order.update(2,17,18);
        assertTrue(order.moved(4,17,18));
        assertFalse(order.moved(3,17,18));
    }

    @Test void nearFarSwapChangesIndicesOnly() {
        int[] data=new int[56];
        for(int v=4;v<8;v++) data[v*7]=Float.floatToIntBits(10);
        int[] original=data.clone();
        var order=new TranslucentOrder(data);
        var out=IntBuffer.allocate(12);
        assertThrows(IllegalStateException.class,()->order.write(out));
        assertTrue(order.update(0,0,0));
        order.write(out);
        assertArrayEquals(new int[]{4,5,6,6,7,4,0,1,2,2,3,0},out.array());
        assertFalse(order.update(1,0,0));
        assertTrue(order.update(12,0,0));
        order.write(out.clear());
        assertArrayEquals(new int[]{0,1,2,2,3,0,4,5,6,6,7,4},out.array());
        assertArrayEquals(original,data);
    }

    @Test void failedIndexUploadRetriesAnIdenticalEyeAndKeepsTieOrder() {
        int[] data=new int[56];
        for (int v=4;v<8;v++) data[v*7]=Float.floatToIntBits(10);
        var order=new TranslucentOrder(data);
        assertTrue(order.update(0,0,0));
        var candidate=new TranslucentOrder(order);
        assertTrue(candidate.update(5,0,0));
        candidate.invalidate();
        assertTrue(candidate.moved(5,0,0));
        assertTrue(candidate.update(5,0,0));
        var indices=IntBuffer.allocate(12);
        candidate.write(indices);
        assertEquals(0,indices.get(0));
        order.write(indices.clear());
        assertEquals(4,indices.get(0));
    }

    @Test void stablePermutationMatchesReferenceOnBothSidesOfRadixThreshold() {
        var random=new Random(38143);
        var sorter=new QuadPermutation();
        for (int n:new int[]{0,1,4,15,16,127,254,255,256,257,1024,8193,37,512}) {
            var input=new float[n+13];
            for (int i=0;i<n;i++) input[i]=switch(i%13) {
                case 0 -> Float.NaN;
                case 1 -> -0f;
                case 2 -> 0f;
                case 3 -> Float.NEGATIVE_INFINITY;
                default -> random.nextInt(24);
            };
            int[] order=new int[n];
            sorter.sort(input,order);
            var expected=IntStream.range(0,n).boxed().sorted((a,b)->Float.compare(input[b],input[a])).mapToInt(i->i).toArray();
            assertArrayEquals(expected,order);
            assertTrue(QuadPermutation.stillOrdered(input,order));
            if (n>1) {
                Arrays.fill(order,0);
                assertFalse(QuadPermutation.stillOrdered(input,order));
            }
        }
    }
}

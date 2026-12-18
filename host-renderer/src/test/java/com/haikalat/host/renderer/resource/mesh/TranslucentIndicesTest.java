package com.haikalat.host.renderer.resource.mesh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TranslucentIndicesTest {
    @Test void usesDiagonalCentresStableTiesAndOnlyTheSubmittedRange() {
        var bytes = ByteBuffer.allocate(4 * 132 * VertexFormat.BYTES).order(ByteOrder.nativeOrder());
        var out = IntBuffer.allocate(132 * 6);
        var sorter = new TranslucentIndices();
        // Grow scratch with one larger batch, then append a short range after another draw.
        sorter.append(bytes,out,0,4*130);
        out.clear().put(99);
        center(bytes,0,200,0);
        center(bytes,1,-10,14);
        center(bytes,2,3,3);
        center(bytes,3,-3,-3);
        sorter.append(bytes,out,4,12);
        assertEquals(19,out.position());
        assertEquals(99,out.get(0));
        assertEquals(8,out.get(1));
        assertEquals(12,out.get(7));
        assertEquals(4,out.get(13));
        assertEquals(4,out.get(18));
        assertEquals(0,bytes.position());
    }

    private static void center(ByteBuffer bytes,int index,float a,float c) {
        bytes.putFloat(4*index*VertexFormat.BYTES+8,a);
        bytes.putFloat((4*index+2)*VertexFormat.BYTES+8,c);
    }
}

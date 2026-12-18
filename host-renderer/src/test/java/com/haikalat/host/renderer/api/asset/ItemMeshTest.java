package com.haikalat.host.renderer.api.asset;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ItemMeshTest {
    @Test void twoCursorsCanBorrowOneBakedShapeWithoutSharingPerStackState() {
        var a=new ItemMesh();
        var raw=new int[32];
        for (int i=0;i<4;i++) raw[8*i+3]=-1;
        a.quad(raw,-1,0,1,0,true);
        a.glint=11;
        a.material=ItemMesh.Material.TRANSLUCENT;
        var template=a.freeze();
        Geometry shape=a.shape();
        assertEquals(Geometry.STRIDE,shape.data().length);
        assertThrows(IllegalStateException.class,()->a.quad(raw,-1,0,1,0,true));
        var b=new ItemMesh();
        b.borrow(template);
        assertEquals(0,b.glint);
        assertEquals(ItemMesh.Material.CUTOUT,b.material);
        assertSame(shape,b.shape());
        a.reset();
        assertEquals(ItemMesh.Material.CUTOUT,a.material);
        a.quad(new int[32],-1,1,0,0,false);
        assertSame(raw,b.face(0).words);
        a.freeze();
        assertSame(Geometry.EMPTY,a.shape());
        b.reset();
        b.borrow(template);
        assertEquals(1,b.size());
        assertSame(shape,b.shape());
    }

    @Test void colorSelectorsAreStaticButDifferentStacksNeverBorrowEachOthersColors() {
        int[] raw=new int[32];
        for (int i=3;i<32;i+=8) raw[i]=-1;
        var first=new ItemMesh();
        first.quad(raw,0,1,0,0,true);
        first.quad(raw,1,0,1,0,true);
        first.resolve(0,0xff123456);
        first.resolve(1,0xff123456);
        var template=first.freeze();
        assertNotSame(Geometry.EMPTY,first.shape());
        assertEquals(0xff123456,first.uniformColor());
        var second=new ItemMesh();
        second.borrow(template);
        assertTrue(second.needsColors());
        assertThrows(IllegalStateException.class, () -> second.color(0));
        assertSame(Geometry.EMPTY,second.shape());
        second.resolve(0,0xff806040);
        assertThrows(IllegalArgumentException.class,() -> second.resolve(0,-1));
        second.resolve(1,-1);
        assertSame(Geometry.EMPTY,second.shape());
        assertEquals(0xff806040,second.color(0));
        assertEquals(0xff123456,first.color(0));
        second.reset();
        second.borrow(template);
        second.resolve(0,-1);
        second.resolve(1,-1);
        assertSame(first.shape(),second.shape());
        assertEquals(-1,second.uniformColor());
    }

    @Test void mixedTintAndPerVertexColorQuadsStayDynamic() {
        var cursor=new ItemMesh();
        int[] raw=new int[32];
        for (int i=3;i<32;i+=8) raw[i]=-1;
        cursor.quad(raw,-1,1,0,0,true);
        cursor.quad(raw,7,0,0,1,true);
        cursor.resolve(1,0xff0000ff);
        cursor.freeze();
        assertSame(Geometry.EMPTY,cursor.shape());
        assertEquals(-1,cursor.color(0));
        assertEquals(0xff0000ff,cursor.color(1));
        cursor.reset();
        cursor.quad(new int[32],-1,0,0,1,true);
        cursor.freeze();
        assertSame(Geometry.EMPTY,cursor.shape());
    }
}

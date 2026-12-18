package com.haikalat.host.minecraft.section;

import com.haikalat.host.renderer.api.input.Cell;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CellAddressTest {
    @Test void everyCenterBorderCornerAndExternalCellIsUnambiguous() {
        boolean[] seen = new boolean[Cell.COUNT];
        int count=0;
        for (int y=-16;y<32;y++) for (int z=-16;z<32;z++) for (int x=-16;x<32;x++) {
            int i = CellAddress.cell(x,y,z);
            if (x<-1 || x>16 || y<-1 || y>16 || z<-1 || z>16) {
                assertEquals(-1,i);
                continue;
            }
            assertFalse(seen[i]);
            seen[i]=true;
            count++;
            int address = CellAddress.source(i);
            int part = address >>> 12;
            assertEquals(x,16*(part%3-1)+(address&15));
            assertEquals(y,16*(part/9-1)+((address>>>8)&15));
            assertEquals(z,16*(part/3%3-1)+((address>>>4)&15));
        }
        assertEquals(Cell.COUNT,count);
    }

    @Test void fluidSurfaceCornerSamplesRemainInsideTheHalo() {
        for (int x=0;x<16;x++) for (int z=0;z<16;z++) {
            for (int dx=-1; dx<=1; dx++) for (int dz=-1; dz<=1; dz++) {
                int i=Cell.index(x+dx,15,z+dz)+Cell.STEP_Y;
                assertEquals(CellAddress.cell(x+dx,16,z+dz),i);
                assertTrue(CellAddress.source(i)>>>12 < 27);
            }
        }
    }
}

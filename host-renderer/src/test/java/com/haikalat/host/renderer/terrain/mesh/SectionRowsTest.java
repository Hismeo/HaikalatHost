package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.terrain.Inputs;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static com.haikalat.host.renderer.api.input.Cell.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SectionRowsTest {
    @Test void masksMatchIndependentNeighbourChecksAcrossTheHaloAndAfterReuse() {
        int cube=SOLID|MODEL|FULL|DIRECTIONAL;
        int[] kinds={AIR,cube,cube,cube,cube,cube,cube,MODEL,FULL|MODEL|SOLID,cube|FLUID,cube|BLOCK_ENTITY,SOLID};
        var random=new Random(0xb10c);
        var rows=new SectionRows();
        int[] cells=new int[COUNT], decoded=new int[COUNT];
        var input=new Inputs.Empty() {
            @Override public int flags(int cell) { return cells[cell]; }
            @Override public int[] decodedFlags() { return decoded; }
        };
        for (int iteration=0;iteration<5;iteration++) {
            for (int i=0;i<COUNT;i++) {
                cells[i]=iteration==0 ? cube : kinds[random.nextInt(kinds.length)];
                decoded[i]=(i&1)==0 ? cells[i] : -1;
            }
            int total=rows.scan(input,()->false), occupied=0;
            for (int y=0;y<16;y++) for (int z=0;z<16;z++) {
                int actual=rows.select(input,y,z), expected=0;
                for (int x=0;x<16;x++) {
                    int cell=index(x,y,z), type=cells[cell];
                    if ((type&SOLID)!=0) occupied++;
                    if ((type&(MODEL|FLUID|BLOCK_ENTITY))==0) continue;
                    int faces=0;
                    for (Cell.Face face:Cell.Face.values()) if ((cells[cell+face.step]&SOLID)==0) faces|=face.bit;
                    if (type==cube && faces==0) continue;
                    expected|=1<<x;
                    assertEquals(type,rows.flags(y,z,x));
                    if ((type&FULL)!=0) assertEquals(faces,rows.candidates(x));
                }
                assertEquals(expected,actual);
            }
            assertEquals(occupied,total);
        }
    }
}

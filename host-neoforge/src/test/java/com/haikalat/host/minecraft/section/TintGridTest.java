package com.haikalat.host.minecraft.section;

import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TintGridTest {
    @Test void negativeCoordinatesAndGenerationRolloverMatchDirectEvaluation() {
        TintGrid grid=new TintGrid();
        Random random=new Random(17);
        for (int pass=0; pass<600; pass++) {
            int radius=pass%9;
            int seed=random.nextInt();
            TintGrid.Source source=(x,y,z) -> x*329431 ^ y*6143 ^ z*4813 ^ seed;
            grid.begin(-64,-32,80,radius);
            for (int i=0; i<80; i++) {
                int x=-66+random.nextInt(20), y=-34+random.nextInt(20), z=78+random.nextInt(20);
                int expected=direct(x,y,z,radius,source);
                assertEquals(expected,grid.get(x,y,z,source));
                assertEquals(expected,grid.get(x,y,z,source));
            }
        }
    }

    @Test void repeatedFacesShareOneBlendAndNeighboursOnlyReadNewSamples() {
        TintGrid grid=new TintGrid();
        grid.begin(0,0,0,2);
        int[] reads=new int[1];
        TintGrid.Source source=(x,y,z) -> {
            reads[0]++;
            return 0xffffffff;
        };
        for (int face=0; face<6; face++) assertEquals(0xffffff,grid.get(3,4,5,source));
        assertEquals(25,reads[0]);
        grid.get(4,4,5,source);
        assertEquals(30,reads[0]);
        grid.get(4,5,5,source);
        assertEquals(55,reads[0]);
    }

    private static int direct(int x,int y,int z,int radius,TintGrid.Source source) {
        if (radius==0) return source.color(x,y,z);
        int result=0;
        for (int shift=0; shift<24; shift+=8) {
            int sum=0;
            for (int px=x-radius;px<=x+radius;px++)
                for (int pz=z-radius;pz<=z+radius;pz++)
                    sum+=(source.color(px,y,pz)>>>shift)&255;
            result|=sum/((radius*2+1)*(radius*2+1))<<shift;
        }
        return result;
    }
}

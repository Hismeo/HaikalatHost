package com.haikalat.host.renderer.terrain.batch;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResidentRowsTest {
    @Test void sparseEditsRetainTheThreeLargestIslandsRegardlessOfVisitOrder() {
        var rows=new ResidentRows();
        var cuts=new TableRanges();
        rows.begin(1300,true);
        for (int i=0;i<1300;i++) rows.map(i,i+1,false);
        assertEquals(1300,rows.plan(cuts));
        rows.commit(1300);
        rows.begin(1300,true);
        for (int i:new int[]{300,900,100,30,405}) assertTrue(rows.map(i,i+1,true));
        assertEquals(74,rows.plan(cuts));
        assertEquals(4,cuts.size());
        assertEquals(30,cuts.start(0));
        assertEquals(101,cuts.end(0));
        assertEquals(300,cuts.start(1));
        assertEquals(405,cuts.start(2));
        assertEquals(900,cuts.start(3));
        rows.begin(1300,true); // no commit after a failed transfer
        assertTrue(rows.map(100,101,true));
    }
}

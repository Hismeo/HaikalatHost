package com.haikalat.host.renderer.terrain.batch;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResidentRowsTest {
    @Test void prefixChangesKeepOverlappingCommandsWithoutRevivingSkippedRows() {
        var rows=new ResidentRows();
        rows.begin(100,true);
        for (int i=0;i<100;i++) rows.map(i,i+1,true);
        rows.commit(100);
        rows.begin(98,true);
        assertEquals(0,rows.align(0,0,1,2,3,true)); // not enough room
        assertEquals(0,rows.align(0,0,2,2,3,false)); // index type changed
        assertEquals(0,rows.align(0,0,2,2,1,true)); // removed tail
        assertEquals(2,rows.align(0,0,2,2,3,true));
        for (int i=2;i<100;i++) assertFalse(rows.map(i,i+1,true));
        assertEquals(0,rows.plan(new TableRanges()));
        rows.commit(100);
        rows.begin(100,true);
        assertEquals(0,rows.align(0,2,0,-2,3,true));
        assertTrue(rows.map(0,1,true));
        assertTrue(rows.map(1,2,true));
        for (int i=2;i<100;i++) assertFalse(rows.map(i,i+1,true));
        assertEquals(2,rows.plan(new TableRanges()));
        rows.commit(100);
        rows.begin(98,false);
        assertEquals(0,rows.align(0,0,2,2,3,true)); // new origin
    }

    @Test void unusedSlotsCannotResurrectOldFilteredCounts() {
        var rows = new ResidentRows();
        var cuts = new TableRanges();
        rows.begin(100,true);
        for (int i=0;i<100;i++) rows.map(i,i+1,true);
        rows.commit(100);

        rows.begin(98,true);
        assertEquals(40,rows.pageStart(38,40,2));
        assertEquals(38,rows.pageStart(38,40,1));
        assertEquals(38,rows.pageStart(38,55,30));
        for (int i=40;i<100;i++) assertFalse(rows.map(i,i+1,true));
        assertEquals(0,rows.plan(cuts));
        rows.commit(100);

        rows.begin(100,true);
        assertTrue(rows.map(38,39,true));
        assertTrue(rows.map(39,40,true));
        assertFalse(rows.map(40,41,true));
        assertEquals(2,rows.plan(cuts));
        rows.begin(98,true); // uncommitted transfer
        assertEquals(38,rows.pageStart(38,40,2));
    }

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

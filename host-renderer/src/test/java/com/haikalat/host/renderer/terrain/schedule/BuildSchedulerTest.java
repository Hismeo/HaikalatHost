package com.haikalat.host.renderer.terrain.schedule;

import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.Inputs;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.upload.SectionUploader;
import com.haikalat.host.renderer.terrain.upload.TerrainArena.Slice;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(8)
class BuildSchedulerTest {
    final Counters counts = new Counters();
    final SectionStore store = new SectionStore(slice -> fail("No live GPU resources expected"));
    final VisibleSections visible = new VisibleSections(counts);
    Runnable flushing = () -> {};
    int aborted;
    final BuildScheduler scheduler = new BuildScheduler(store,visible,new SectionUploader() {
        public Slice upload(SectionMesh mesh,Slice previous,float x,float y,float z) { return fail(); }
        public void flush() { flushing.run(); }
        public void discardPending() { aborted++; }
        public void retire(Slice mesh) { assertNull(mesh); }
    },counts,new RenderOptions.Terrain(1,false,false,false));
    boolean reorder;

    void prepare(Inputs source) {
        var f=Inputs.frame(1,1,1);
        var frustum=new Frustum();
        frustum.update(f);
        store.synchronize(f,source);
        reorder=visible.update(store,f,frustum);
    }

    void advance(Inputs source) {
        var frame=Inputs.frame(1,1,1);
        scheduler.beginFrame(frame);
        scheduler.update(frame,source,reorder);
        reorder=false;
    }

    void drain(Inputs source) throws InterruptedException {
        while (!scheduler.drained()) {
            advance(source);
            if (!scheduler.drained()) Thread.sleep(1);
        }
    }

    @AfterEach void cleanup() { scheduler.close(); }

    @Test void emptyCellsAndRepeatedEditsDoNotCreateWorkerJobsOrDuplicateQueues() {
        var source=new Inputs() {
            public long knownAir(int x,int z,int bottom,int count) { return 1; }
        };
        prepare(source);
        advance(source);
        assertEquals(1,source.captures);
        assertTrue(scheduler.drained());
        var s=store.find(0,0,0);
        assertTrue(s.compiled);
        assertEquals(0,visible.rendered());
        for (int i=0;i<100;i++) scheduler.dirty(s,i==60);
        assertEquals(1,scheduler.pending());
        prepare(source);
        assertFalse(reorder);
        advance(source);
        assertEquals(2,source.captures);
        assertEquals(source.begin,source.end);
        assertEquals(0,counts.uploads);
        assertEquals(1,counts.traversals);
    }

    @Test void deferredLightRetriesAndCaptureCannotPublishAStaleResult() {
        var source=new Inputs() {
            @Override public Snapshot capture(int x,int y,int z) {
                if (++captures==1) scheduler.dirty(store.find(x,y,z),true);
                return null;
            }
        };
        source.lit=false;
        prepare(source);
        advance(source);
        assertEquals(1,scheduler.pending());
        assertEquals(0,source.captures);
        source.lit=true;
        advance(source);
        assertEquals(2,source.captures);
        assertEquals(1,counts.emptySections);
        assertTrue(store.find(0,0,0).compiled);
    }

    @Test void queueBreakdownAccountsForOneAcceptedJobExactlyOnce() throws InterruptedException {
        var source = new Inputs() {
            public Snapshot capture(int x,int y,int z) { return new Empty(); }
        };
        source.lit = false;
        prepare(source);
        advance(source);
        var section = store.find(0,0,0);
        assertNotEquals(0, section.blockedAt);
        source.lit = true;
        advance(source);
        drain(source);
        assertEquals(0, section.blockedAt);
        assertEquals(1, counts.queued.count());
        assertEquals(1, counts.dependencies.count());
        assertEquals(counts.dependencies.total(), counts.lightWait.total());
        assertEquals(0, counts.neighborWait.total());
        assertEquals(counts.queued.total(), counts.admission.total() + counts.dependencies.total()
                + counts.capture.total() + counts.executor.total());
        assertEquals(counts.queued.count(), counts.build.count());
    }

    @Test void notificationsWakeOnlyAdjacentWaitersAndNeverAdmitTwice() {
        var source = new Inputs();
        source.lit = false;
        prepare(source);
        advance(source);
        advance(source);
        assertFalse(scheduler.drained());
        scheduler.loaded(1,1);
        assertFalse(scheduler.drained());
        assertEquals(1, scheduler.pending());
        source.lit = true;
        scheduler.loaded(1,0);
        assertFalse(scheduler.drained());
        scheduler.loaded(1,0);
        for (int i=0; i<30; i++) scheduler.dirty(store.find(0,0,0),false);
        assertEquals(1,scheduler.pending());
        advance(source);
        assertEquals(1,source.captures);
        assertTrue(scheduler.drained());
    }

    @Test void lightNotificationMakesBlockedWorkEligibleImmediately() {
        var source = new Inputs();
        source.lit = false;
        prepare(source);
        advance(source);
        source.lit = true;
        scheduler.dirty(store.find(0,0,0),false);
        assertFalse(scheduler.drained());
        advance(source);
        assertEquals(1,source.captures);
    }

    @Test void newlyUnblockedHolesPrecedeLightingRevisionsButNotPlayerEdits() {
        prepare(new Inputs());
        var s=store.find(0,0,0);
        int ordinary=ReadySections.priority(s);
        s.blocked(10,0);
        assertEquals(ordinary,ReadySections.priority(s));
        s.blocked(20,4|8);
        s.columnArrived(8,20,new com.haikalat.host.renderer.terrain.section.Section.Arrival());
        assertEquals(ordinary,ReadySections.priority(s));
        s.columnArrived(4,21,new com.haikalat.host.renderer.terrain.section.Section.Arrival());
        int firstMesh=ReadySections.priority(s);
        s.compiled=true;
        int rebuild=ReadySections.priority(s);
        s.urgent=true;
        int edit=ReadySections.priority(s);
        assertTrue(edit<firstMesh && firstMesh<rebuild && rebuild<ordinary);
        s.urgent=false;
        s.compiled=false;
        s.blocked(22,4);
        assertEquals(ordinary,ReadySections.priority(s));
    }

    @Test void waitingHolesAndRegularWorkShareTheWindowAcrossFrames() {
        prepare(new Inputs() {
            @Override public boolean loaded(int x,int z) { return z==0 && x>=0 && x<=4; }
        });
        var q = new ReadySections();
        var wave=new com.haikalat.host.renderer.terrain.section.Section.Arrival();
        for (int x=0;x<=4;x++) {
            var s=store.find(x,0,0);
            s.row=x;
            if (x==1 || x==2) {
                s.blocked(100,1);
                s.columnArrived(1,101,wave);
            }
            s.urgent=x==4;
            s.compiled=x==3;
            q.add(s);
        }
        assertEquals(4,q.poll().x);
        assertEquals(1,q.poll().x);
        // A visibility reorder before the next admission must not reset the turn.
        q.clear();
        for (int x:new int[]{0,2,3}) q.add(store.find(x,0,0));
        assertEquals(3,q.poll().x);
        assertEquals(2,q.poll().x);
        assertEquals(0,q.poll().x);
        assertTrue(q.isEmpty());
    }

    @Test void largeArrivalWaveStillServesRebuildsAndShrinksAfterReorder() {
        prepare(new Inputs() {
            @Override public boolean loaded(int x,int z) { return z==0; }
        });
        var q = new ReadySections();
        var wave = new com.haikalat.host.renderer.terrain.section.Section.Arrival();
        for (int row=0;row<9;row++) {
            var s = store.find(row-4,0,0);
            s.row = row;
            if (row<2) s.compiled = true;
            else {
                s.blocked(100,1);
                s.columnArrived(1,101,wave);
            }
            q.add(s);
        }
        for (int row : new int[]{2,3,4,0}) assertEquals(row,q.poll().row);
        q.truncate(7);
        for (int row : new int[]{5,1,6}) assertEquals(row,q.poll().row);
        assertTrue(q.isEmpty());
    }

    @Test void finalArrivalPromotesAlreadyQueuedHoleExactlyOnce() {
        var input = new Inputs() {
            final java.util.List<Integer> order=new java.util.ArrayList<>();
            boolean neighbors;
            @Override public boolean loaded(int x,int z) {
                return z==0 && (x==0 || x==1) || neighbors;
            }
            @Override public Snapshot capture(int x,int y,int z) {
                order.add(x);
                return null;
            }
        };
        prepare(input);
        advance(input);
        assertEquals(java.util.List.of(0),input.order);
        var hole=store.find(1,0,0);
        assertTrue(hole.lastMissingNeighbor());
        scheduler.dirty(store.find(0,0,0),false);
        scheduler.dirty(hole,false);
        input.neighbors=true;
        scheduler.loaded(1,1);
        scheduler.loaded(1,-1);
        assertFalse(hole.neighborsArrived());
        scheduler.loaded(2,0);
        scheduler.loaded(2,0);
        assertTrue(hole.neighborsArrived());
        assertEquals(2,scheduler.pending());
        advance(input);
        assertEquals(java.util.List.of(0,1,0),input.order);
        assertTrue(scheduler.drained());
    }

    @Test void readinessFollowsVisibilityAndAllDependencies() {
        var source = new Inputs();
        prepare(source);
        assertTrue(visible.current(store));
        source.lit = false;
        advance(source);
        assertFalse(scheduler.drained());
        var s = store.find(0,0,0);
        long first = s.blockedAt;
        s.blocked(first + 20, 4|8);
        var wave = new com.haikalat.host.renderer.terrain.section.Section.Arrival();
        s.columnArrived(4,first+21,wave);
        assertEquals(-1,s.notificationDelay(first+25));
        s.columnArrived(8,first+26,wave);
        s.columnArrived(8,first+27,wave);
        assertEquals(0,s.beforeFrame(first+30));
        assertEquals(4,s.afterSchedule(first+30));
        wave.scheduled(first+27,first+29);
        assertEquals(0,s.beforeFrame(first+28));
        assertEquals(2,s.afterSchedule(first+28));
        assertEquals(1,s.beforeFrame(first+30));
        assertEquals(1,s.afterSchedule(first+30));
        assertEquals(4,s.afterSchedule(first+33));
        assertEquals(4,s.notificationDelay(first+30));
        s.blocked(first + 35, 8);
        assertEquals(-1,s.notificationDelay(first+36));
        s.blocked(first + 42, 0);
        assertFalse(s.lastMissingNeighbor());
        assertEquals(27,s.lightWait(first + 49));
        assertEquals(7,s.retryWindow(first + 49));
        source.lit = true;
        scheduler.loaded(0,0);
        advance(source);
        assertTrue(scheduler.drained());
        assertFalse(visible.current(store), "opening a cell can expose new work next frame");
        prepare(source);
        assertTrue(visible.current(store));
        store.loaded(2,0);
        assertFalse(visible.current(store));
        prepare(source);
        assertTrue(visible.current(store));
        visible.invalidate();
        assertFalse(visible.current(store));
    }

    @Test void captureFailureRestoresTicketAndEndsBorrow() {
        var source=new Inputs() {
            public Snapshot capture(int x,int y,int z) { throw new IllegalStateException("capture failed"); }
        };
        prepare(source);
        assertThrows(IllegalStateException.class,() -> advance(source));
        assertEquals(1,source.end);
        assertEquals(0,store.find(0,0,0).inFlight);
        assertEquals(1,scheduler.pending());
    }

    @Test void staleBuildCannotReplaceNewCoordinates() throws InterruptedException {
        var started=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var source=new Inputs() {
            public Snapshot capture(int x,int y,int z) {
                if (captures++>0) return null;
                return new Empty() {
                    public void extras(VertexSink output) {
                        started.countDown();
                        try { release.await(); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                };
            }
        };
        prepare(source);
        advance(source);
        try {
            assertTrue(started.await(4,TimeUnit.SECONDS));
            store.unload(0,0);
            store.loaded(0,0);
            prepare(source);
            assertTrue(reorder);
        } finally { release.countDown(); }
        advance(source);
        drain(source);
        assertEquals(1,counts.discarded);
        assertEquals(0, counts.queued.count());
        assertEquals(0, counts.capture.count());
        assertEquals(1,counts.emptySections);
        assertEquals(0,counts.uploads);
        assertTrue(store.find(0,0,0).compiled);
    }

    @Test void failedUploadReleasesTicketAndIsRetriedWithoutDuplicateTiming() throws InterruptedException {
        var source = new Inputs() {
            public Snapshot capture(int x,int y,int z) { return new Empty(); }
        };
        flushing = () -> { throw new IllegalStateException("transfer failed"); };
        prepare(source);
        advance(source);
        var failure = assertThrows(IllegalStateException.class, () -> drain(source));
        assertEquals("transfer failed", failure.getMessage());
        var section = store.find(0,0,0);
        assertEquals(0, section.inFlight);
        assertFalse(section.compiled);
        assertEquals(1, scheduler.pending());
        assertEquals(1, aborted);
        assertEquals(0, counts.build.count());
        flushing = () -> {};
        drain(source);
        assertTrue(section.compiled);
        assertEquals(1, counts.build.count());
        assertEquals(1, counts.discarded);
    }

    @Test void invalidationDuringTransferCannotPublishThePreviousRevision() throws InterruptedException {
        var source = new Inputs() {
            public Snapshot capture(int x,int y,int z) { captures++; return new Empty(); }
        };
        prepare(source);
        var section = store.find(0,0,0);
        flushing = () -> {
            flushing = () -> {};
            scheduler.dirty(section,true);
        };
        advance(source);
        drain(source);
        assertEquals(1, section.publication);
        assertEquals(2, source.captures);
        assertEquals(1, counts.discarded);
        assertEquals(1, counts.build.count());
    }

    @Test void genuineWorkerFailureIsReportedWithCoordinates() {
        var source=new Inputs() {
            public Snapshot capture(int x,int y,int z) {
                return new Empty() {
                    public int flags(int i) { throw new IllegalArgumentException("bad input"); }
                };
            }
        };
        prepare(source);
        advance(source);
        var failure=assertThrows(IllegalStateException.class,()->drain(source));
        assertTrue(failure.getMessage().contains("0,0,0"));
        assertInstanceOf(IllegalArgumentException.class,failure.getCause());
    }
}

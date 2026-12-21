package com.haikalat.host.renderer.terrain.schedule;

import com.haikalat.host.renderer.api.input.BorderInput;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.Inputs;
import com.haikalat.host.renderer.terrain.mesh.BorderMesh;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.section.Section;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.upload.SectionUploader;
import com.haikalat.host.renderer.terrain.upload.TerrainArena.Slice;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(8)
class BuildSchedulerTest {
    final Counters counts = new Counters();
    final List<Slice> created = new ArrayList<>(), retired = new ArrayList<>();
    final List<SectionMesh> staged = new ArrayList<>();
    boolean allowUploads;
    Consumer<Slice> retiring = slice -> {};
    Consumer<SectionMesh> uploading = mesh -> {};
    Runnable discarding = () -> {};
    final SectionStore store = new SectionStore(this::retire);
    final VisibleSections visible = new VisibleSections(counts);
    Runnable flushing = () -> {};
    int aborted;
    final BuildScheduler scheduler = new BuildScheduler(store,visible,new SectionUploader() {
        public Slice upload(SectionMesh mesh,Slice previous,float x,float y,float z) {
            assertTrue(allowUploads,"Unexpected GPU data");
            staged.add(mesh);
            uploading.accept(mesh);
            var slice = stub(mesh);
            created.add(slice);
            return slice;
        }
        public void flush() { flushing.run(); }
        public void discardPending() { aborted++; discarding.run(); }
        public void retire(Slice mesh) { BuildSchedulerTest.this.retire(mesh); }
    },counts,new RenderOptions.Terrain(1,false,false,false));
    boolean reorder;

    private void retire(Slice slice) {
        assertNotNull(slice);
        assertFalse(retired.contains(slice),"Double retirement");
        retired.add(slice);
        retiring.accept(slice);
    }

    // Distinct allocation identities without a GL context.
    private static Slice stub(SectionMesh mesh) {
        try {
            var constructor = Slice.class.getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            return (Slice)constructor.newInstance(mesh,null,null,null,null,1L,null);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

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

    static class Partial extends Inputs implements BorderInput {
        int absent = BorderInput.column(1,0);
        boolean neighbors;
        Runnable onBuild = () -> {};
        public boolean loaded(int x,int z) { return neighbors || z==0 && x>=0 && x<=2; }
        public long knownAir(int x,int z,int bottom,int count) { return x<2 ? 1 : 0; }
        public View capture(int x,int y,int z) {
            if (x!=2) return null;
            captures++;
            int missing=absent;
            class Data extends Inputs.Empty implements View {
                public int missingColumns() { return missing; }
                public void extras(VertexSink out) { onBuild.run(); }
            }
            return new Data();
        }
    }

    private Partial crossIntoMissingEdge() {
        var input = new Partial();
        var prior = Inputs.frame(-1,1,1);
        scheduler.beginFrame(prior);
        scheduler.update(prior,input,false);
        prepare(input);
        advance(input);
        assertEquals(0, input.captures);
        assertTrue(store.find(2,0,0).lastMissingNeighbor());
        return input;
    }

    @Test void aMissingCornerInsideTheViewCanWakeAWaitingBuild() throws InterruptedException {
        var input = new Partial() {
            @Override public boolean loaded(int x,int z) {
                return x>=0 && x<=3 && Math.abs(z)<=1 && (neighbors || x!=1 || z!=1);
            }
            @Override public boolean finishAir(int x,int y,int z) { return x!=2 || z!=0; }
            @Override public long knownAir(int x,int z,int bottom,int count) { return x==2 && z==0 ? 0 : 1; }
        };
        var prior = Inputs.frame(-1,1,1);
        scheduler.beginFrame(prior);
        scheduler.update(prior,input,false);
        prepare(input);
        advance(input);
        assertEquals(0, input.captures);
        input.neighbors = true;
        input.absent = 0;
        scheduler.loaded(1,1);
        advance(input);
        assertEquals(1, input.captures);
        drain(input);
        assertEquals(0,counts.provisionalBuild.count());
    }

    @Test void cornersBeyondTheCardinalHaloMustNotDelayTheFirstMesh() {
        assertTrue(BuildScheduler.expectsCorner(-17,1,16));
        assertTrue(BuildScheduler.expectsCorner(13,-12,16));
        assertFalse(BuildScheduler.expectsCorner(13,-13,16));
        assertFalse(BuildScheduler.expectsCorner(18,0,16));
    }

    @Test void movingEdgeCapturesTheArrivedNeighborsOnlyOnce() throws InterruptedException {
        var input = crossIntoMissingEdge();
        input.neighbors = true;
        input.absent = 0;
        scheduler.loaded(3,0);
        scheduler.loaded(2,1);
        scheduler.loaded(2,-1);
        advance(input);
        assertEquals(1, input.captures);
        drain(input);
        assertEquals(0, counts.provisionalBuild.count());
        assertNull(store.find(2,0,0).border);
    }

    @Test void playerEditBypassesAnOutstandingEdgeWait() throws InterruptedException {
        var input = crossIntoMissingEdge();
        scheduler.dirty(store.find(2,0,0),true);
        advance(input);
        assertEquals(1, input.captures);
        drain(input);
        assertEquals(1, counts.provisionalBuild.count());
    }

    @Test void missingEdgeFinishesEvenWithoutNotifications() throws InterruptedException {
        var input = crossIntoMissingEdge();
        drain(input);
        assertEquals(1, input.captures);
        assertEquals(1, counts.provisionalBuild.count());
        assertTrue(store.find(2,0,0).compiled);
        assertEquals(input.begin,input.end);
    }

    @Test void aNormalMeshJoinsTheNextBatchBeforeSelection() throws InterruptedException {
        var input = new Partial();
        prepare(input);
        advance(input);
        while (scheduler.readyToUpload()==0) Thread.sleep(1);
        scheduler.publishEdits(Inputs.frame(1,1,1));
        assertFalse(store.find(2,0,0).compiled);
        scheduler.beginFrame(Inputs.frame(1,1,1));
        assertTrue(store.find(2,0,0).compiled);
        assertEquals(1,input.captures);
    }

    @Test void aPlayerEditMayStillPublishAtTheSecondOpportunity() throws InterruptedException {
        var input = new Partial();
        prepare(input);
        scheduler.dirty(store.find(2,0,0),true);
        advance(input);
        while (scheduler.readyToUpload()==0) Thread.sleep(1);
        scheduler.publishEdits(Inputs.frame(1,1,1));
        assertTrue(store.find(2,0,0).compiled);
        assertEquals(1,input.captures);
    }

    @Test void aReadyEditPassesOrdinaryResultsWithoutFlushingThem() throws InterruptedException {
        var input = new Partial() {
            boolean edited;
            @Override public View capture(int x,int y,int z) {
                return super.capture(edited && x==1 ? 2 : x,y,z);
            }
        };
        prepare(input);
        advance(input);
        while (scheduler.readyToUpload()==0) Thread.sleep(1);
        var ordinary = store.find(2,0,0);
        var edited = store.find(1,0,0);
        var frame = Inputs.frame(1,1,1);
        input.edited = true;
        scheduler.dirty(edited,true);
        scheduler.update(frame,input,false);
        while (scheduler.readyToUpload()<2) Thread.sleep(1);
        scheduler.publishEdits(frame);
        assertFalse(edited.dirty);
        assertTrue(ordinary.dirty);
        assertEquals(1,scheduler.readyToUpload());
        scheduler.beginFrame(frame);
        assertTrue(scheduler.drained());
        assertFalse(ordinary.dirty);
    }

    @Test void aQueuedOversizedMeshGetsTheFirstSlotDespiteNewEditsEveryFrame() throws Exception {
        var input = new UploadInput(2,1);
        var rows = completed(input,1);
        var frame = Inputs.frame(1,1,1);
        var edit = rows.getFirst();
        var ordinary = rows.getLast();
        scheduler.publishEdits(frame);
        assertFalse(edit.dirty);
        assertTrue(ordinary.dirty);
        for (int i=0; i<4; i++) {
            scheduler.dirty(edit,true);
            scheduler.update(frame,input,false);
            while (scheduler.readyToUpload()<2) Thread.sleep(1);
            scheduler.beginFrame(frame);
            if (!ordinary.dirty) {
                assertTrue(i>0,"The first contested upload goes to the player");
                assertTrue(staged.getLast().bytes()>(4<<20));
                assertTrue(edit.dirty);
                scheduler.publishEdits(frame);
                assertTrue(edit.dirty,"Late edits share the exhausted byte budget");
                assertEquals(1,scheduler.readyToUpload());
                scheduler.beginFrame(frame);
                assertTrue(scheduler.drained());
                assertEquals(0,counts.discarded);
                return;
            }
            assertFalse(edit.dirty);
        }
        fail("A stream of edits kept the oversized ordinary head waiting");
    }

    @Test void competingCompletionsKeepTheirTurnAcrossSingleUploadFrames() throws Exception {
        var input = new UploadInput(2,-1);
        var rows = completed(input,1);
        var frame = Inputs.frame(1,1,1);
        uploading = mesh -> transferTime(1_000_000L);
        for (int i=0; i<4; i++) {
            if (i!=0) {
                scheduler.dirty(rows.getFirst(),true);
                scheduler.update(frame,input,false);
                while (scheduler.readyToUpload()<2) Thread.sleep(1);
            }
            scheduler.beginFrame(frame);
            scheduler.publishEdits(frame);
            assertEquals(i+1,counts.uploads);
            assertEquals(i==3,rows.getFirst().dirty);
            assertEquals(i!=3,rows.getLast().dirty);
        }
        scheduler.beginFrame(frame);
        assertTrue(scheduler.drained());
    }

    @Test void earlyBatchUsesLeftoverBytesForTheOtherHeadWithoutTakingTheOversizedEdit() throws Exception {
        var rows = completed(new UploadInput(3,1),2);
        var frame = Inputs.frame(1,1,1);
        uploading = mesh -> transferTime(-5_000_000_000L);
        scheduler.beginFrame(frame);
        scheduler.publishEdits(frame);
        assertFalse(rows.get(0).dirty);
        assertTrue(rows.get(1).dirty);
        assertFalse(rows.get(2).dirty);
        assertEquals(2,counts.uploads);
        assertEquals(1,scheduler.readyToUpload());
        scheduler.beginFrame(frame);
        assertTrue(staged.getLast().bytes()>(4<<20));
        assertTrue(scheduler.drained());
    }

    @Test void missingColumnsDoNotBlockDistantMeshesOrBypassCenterLight() throws InterruptedException {
        var input=new Partial();
        prepare(input);
        advance(input);
        drain(input);
        var section=store.find(2,0,0);
        assertTrue(section.compiled);
        assertNotNull(section.border);
        assertEquals(1,counts.provisionalBuild.count());
        assertEquals(0,counts.neighborWait.total());
        long publication=section.publication;
        long uploads=counts.uploads;
        input.absent=0;
        scheduler.loaded(3,0);
        scheduler.loaded(3,0);
        scheduler.relight(section,3,0);
        assertEquals(1,scheduler.pending());
        input.lit=false;
        advance(input);
        assertEquals(1,input.captures);
        input.lit=true;
        scheduler.loaded(2,0);
        drain(input);
        assertNull(section.border);
        assertEquals(1,counts.borderPatch.count());
        assertEquals(publication,section.publication);
        assertEquals(uploads,counts.uploads);
        assertFalse(section.dirty);
        assertEquals(0,section.inFlight);
        assertNotEquals(section.row,visible.nextDirty(section.row));
        assertEquals(2,input.captures);
        scheduler.loaded(3,0);
        assertTrue(scheduler.drained());
    }

    @Test void arrivalDuringBuildPublishesThenRepairsAndLocalChangesWinOverPatches() throws Exception {
        var input=new Partial();
        input.absent |= BorderInput.column(1,1);
        var started=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        input.onBuild=() -> {
            started.countDown();
            try { assertTrue(release.await(3,TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new AssertionError(e); }
        };
        prepare(input);
        advance(input);
        assertTrue(started.await(3,TimeUnit.SECONDS));
        input.absent=BorderInput.column(1,1);
        scheduler.loaded(3,0);
        release.countDown();
        drain(input);
        var section=store.find(2,0,0);
        assertEquals(1,counts.provisionalBuild.count());
        assertEquals(0,counts.discarded);
        assertEquals(1,counts.borderPatch.count());
        assertNotNull(section.border);
        input.absent=0;
        scheduler.loaded(3,1);
        scheduler.dirty(section,true);
        drain(input);
        assertNull(section.border);
        assertEquals(3,input.captures);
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

    @Test void repeatedCaptureInvalidationLeavesOtherRowsEligibleAndRetriesNextRound() {
        var input = new Inputs() {
            boolean invalidate = true;
            @Override public boolean loaded(int x,int z) { return z==0 && (x==0 || x==-1); }
            @Override public Snapshot capture(int x,int y,int z) {
                if (x==0) {
                    captures++;
                    if (invalidate) scheduler.dirty(store.find(x,y,z),true);
                }
                return null;
            }
        };
        prepare(input);
        advance(input);
        var center = store.find(0,0,0);
        assertEquals(2,input.captures);
        assertTrue(store.find(-1,0,0).compiled);
        assertTrue(center.urgent);
        assertEquals(0,center.inFlight);
        assertEquals(1,scheduler.pending());
        advance(input);
        assertEquals(4,input.captures);
        input.invalidate = false;
        advance(input);
        assertEquals(5,input.captures);
        assertTrue(center.compiled);
        assertTrue(scheduler.drained());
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

    @Test void repeatedRebuildsCannotStarveFirstBuildsInSingleJobWindows() {
        prepare(new Inputs() {
            @Override public boolean loaded(int x,int z) { return z==0 && (x==0 || x==1); }
        });
        var q = new ReadySections();
        var rebuild = store.find(0,0,0);
        var first = store.find(1,0,0);
        rebuild.compiled = true;
        for (int turn=0; turn<4; turn++) {
            // A full direction change between one-job frames cannot erase the turn.
            q.clear();
            q.add(first);
            q.add(rebuild);
            if (q.poll()==first) {
                assertTrue(turn>0);
                assertSame(rebuild,q.poll());
                return;
            }
        }
        fail("A continuous stream of rebuilds blocked the ordinary first mesh");
    }

    @Test void continuousPlayerEditsLeaveTurnsForEveryOtherReadyLane() {
        prepare(new Inputs() {
            @Override public boolean loaded(int x,int z) { return z==0; }
        });
        var q = new ReadySections();
        var wave = new Section.Arrival();
        for (int x=-3; x<=3; x++) {
            var s = store.find(x,0,0);
            s.row = x+3;
            s.urgent = x==-3;
            s.compiled = x==2;
            if (x>=-2 && x<2) {
                s.blocked(10,1);
                s.columnArrived(1,20,wave);
            }
            q.add(s);
        }
        int players=0, holes=0, rebuilds=0, ordinary=0;
        for (int i=0; i<64; i++) {
            var s = q.poll();
            if (i==0) assertTrue(s.urgent);
            if (s.urgent) players++;
            else if (s.neighborsArrived()) holes++;
            else if (s.compiled) rebuilds++;
            else ordinary++;
            q.add(s);
        }
        assertTrue(players>holes && holes>rebuilds && rebuilds>ordinary && ordinary>0,
                () -> "Every lane must make progress with its priority intact");
        q.clear();
        var only = store.find(-3,0,0);
        for (int i=0; i<16; i++) {
            q.add(only);
            assertSame(only,q.poll());
        }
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
        assertEquals(7,q.readyHoles());
        for (int row : new int[]{2,3,4,0}) assertEquals(row,q.poll().row);
        assertEquals(4,q.readyHoles());
        q.truncate(7);
        assertEquals(2,q.readyHoles());
        for (int row : new int[]{5,1,6}) assertEquals(row,q.poll().row);
        assertEquals(0,q.readyHoles());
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

    @Test void failedReadinessProbeDoesNotLoseThePolledSection() throws InterruptedException {
        var input = new Inputs() {
            @Override public boolean lightReady(int x,int y,int z) {
                if (begin==1) throw new IllegalStateException("light probe failed");
                return true;
            }
        };
        prepare(input);
        assertThrows(IllegalStateException.class,() -> advance(input));
        assertEquals(0,scheduler.building());
        assertEquals(1,scheduler.pending());
        assertEquals(input.begin,input.end);
        drain(input);
        assertTrue(store.find(0,0,0).compiled);
    }

    @Test void closingInAnAirProbeDoesNotPublishTheSection() {
        var input = new Inputs() {
            @Override public boolean finishAir(int x,int y,int z) {
                scheduler.close();
                return true;
            }
        };
        prepare(input);
        var center = store.find(0,0,0);
        advance(input);
        assertFalse(center.compiled);
        assertEquals(0,counts.earlyAir);
        assertEquals(0,counts.emptySections);
        assertEquals(input.begin,input.end);
        assertTrue(scheduler.drained());
    }

    @Test void closingInACaptureHookDoesNotResurrectWork() {
        var input = new Inputs() {
            @Override public Snapshot capture(int x,int y,int z) {
                scheduler.close();
                return new Empty();
            }
        };
        prepare(input);
        advance(input);
        assertEquals(0,store.find(0,0,0).inFlight);
        assertEquals(input.begin,input.end);
        assertTrue(scheduler.drained());
    }

    @Test void failedConnectivityProbeCanRetryTheSameTicket() throws InterruptedException {
        var input = new Inputs() {
            @Override public Snapshot capture(int x,int y,int z) { captures++; return new Empty(); }
            @Override public boolean openAtCapture(int x,int y,int z,int threshold) {
                if (captures==1) throw new IllegalStateException("probe failed");
                return true;
            }
        };
        prepare(input);
        assertThrows(IllegalStateException.class,() -> advance(input));
        var section = store.find(0,0,0);
        assertEquals(0,section.inFlight);
        assertEquals(0,scheduler.building());
        assertEquals(1,scheduler.pending());
        assertEquals(input.begin,input.end);
        drain(input);
        assertTrue(section.compiled);
        assertEquals(1,counts.earlyConnectivity);
    }

    @Test void borderProbeFailureOrInvalidationCannotPublishEarlyConnectivity() throws InterruptedException {
        var input = new Inputs() {
            @Override public boolean openAtCapture(int x,int y,int z,int threshold) { return true; }
            @Override public Snapshot capture(int x,int y,int z) {
                captures++;
                class Data extends Empty implements BorderInput.View {
                    public int missingColumns() {
                        if (captures == 1) throw new IllegalArgumentException("missing columns");
                        if (captures == 2) scheduler.dirty(store.find(x,y,z),true);
                        return 0;
                    }
                }
                return new Data();
            }
        };
        prepare(input);
        assertThrows(IllegalArgumentException.class,() -> advance(input));
        var section = store.find(0,0,0);
        assertEquals(0,section.connectivity);
        assertEquals(0,section.inFlight);
        assertEquals(0,scheduler.building());
        assertEquals(1,scheduler.pending());
        drain(input);
        assertEquals(3,input.captures);
        assertEquals(1,counts.earlyConnectivity);
        assertEquals(0,counts.discarded);
    }

    @Test void rejectedJobPreservesTheRepairUntilAnExecutorAcceptsIt() throws Exception {
        var input = new Partial();
        prepare(input);
        var section = store.find(2,0,0);
        int old = BorderInput.column(0,1);
        var border = section.border = new BorderMesh(old);
        section.awaitingColumns = section.borderChanges = old;
        // Fail the first worker launch, then restore the real executor for the retry.
        var field = BuildScheduler.class.getDeclaredField("pool");
        field.setAccessible(true);
        var pool = (ThreadPoolExecutor)field.get(scheduler);
        var factory = pool.getThreadFactory();
        pool.setThreadFactory(task -> { throw new RejectedExecutionException(); });
        try {
            assertThrows(RejectedExecutionException.class,() -> advance(input));
        } finally {
            pool.setThreadFactory(factory);
        }
        assertEquals(0,scheduler.building());
        assertEquals(0,section.inFlight);
        assertSame(border,section.border);
        assertEquals(old,section.awaitingColumns);
        assertEquals(old,section.borderChanges);
        assertEquals(1,scheduler.pending());
        drain(input);
        assertEquals(input.absent,section.border.missing);
        assertEquals(1,counts.provisionalBuild.count());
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

    private static final int WORDS = 40 * 4 * SectionMesh.WORDS;

    private static final class UploadInput extends Partial {
        final int count, oversized;
        UploadInput(int count,int oversized) {
            this.count=count;
            this.oversized=oversized;
        }
        @Override public boolean loaded(int x,int z) { return x>=0 && x<count && z==0; }
        @Override public long knownAir(int x,int z,int bottom,int height) { return 1; }
        @Override public View capture(int x,int y,int z) {
            class Data extends Empty implements View {
                public int missingColumns() { return 0; }
                public void extras(VertexSink out) {
                    // 40,000 ordinary quads exceed even the maximum 4 MiB budget.
                    int quads = x==oversized ? 40_000 : 40;
                    for (int i=0; i<quads*4; i++) out.vertex(Layer.SOLID,0,0,0,-1,0,0,0);
                }
            }
            return new Data();
        }
    }

    private List<Section> edits(int count) throws Exception {
        return completed(new UploadInput(count,-1),count);
    }

    /** A single worker gives deterministic ordering inside each completion queue. */
    private List<Section> completed(UploadInput input,int edits) throws Exception {
        allowUploads = true;
        prepare(input);
        var rows = new ArrayList<Section>();
        var old = new SectionMesh(SectionMesh.EMPTY.layers(),0,new long[0],new long[0],0);
        for (int i=0; i<input.count; i++) {
            Section s = store.find(i,0,0);
            rows.add(s);
            store.publish(s,old,stub(old));
            scheduler.dirty(s,i<edits);
        }
        advance(input);
        while (scheduler.readyToUpload()<input.count) Thread.sleep(1);
        transferTime(-5_000_000_000L);
        return rows;
    }

    @Test void discardedEditsPayForDequeueWorkButNotForUploadCapacity() throws Exception {
        var rows = edits(3);
        var frame = Inputs.frame(1,1,1);
        var budget = BuildScheduler.class.getDeclaredField("budget");
        budget.setAccessible(true);
        budget.set(scheduler,new com.kaleblangley.haikalat.gpu.transfer.UploadBudget(1,1));
        for (int i=0; i<2; i++) scheduler.dirty(rows.get(i),true);
        scheduler.publishEdits(frame);
        assertEquals(2,counts.discarded);
        assertEquals(0,counts.uploads);
        assertEquals(1,scheduler.readyToUpload());
        scheduler.publishEdits(frame);
        assertEquals(1,scheduler.readyToUpload(),"A second publish must not renew the frame allowance");
        scheduler.beginFrame(frame);
        assertEquals(1,counts.uploads);
        assertFalse(rows.getLast().dirty);
    }

    @Test void staleHeadDoesNotTakeFirstLargeUploadException() throws Exception {
        var rows=completed(new UploadInput(2,1),2);
        scheduler.dirty(rows.getFirst(),true);
        scheduler.publishEdits(Inputs.frame(1,1,1));
        assertEquals(1,counts.discarded);
        assertEquals(1,counts.uploads);
        assertTrue(staged.getFirst().bytes() > (4<<20));
        assertFalse(rows.getLast().dirty);
    }

    /** For tests of other limits, exclude class loading and GC from the time limit. */
    private void transferTime(long nanos) {
        try {
            var elapsed = BuildScheduler.class.getDeclaredField("transferNanos");
            elapsed.setAccessible(true);
            elapsed.setLong(scheduler,nanos);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private void traversal(Runnable before,Consumer<Section> after) {
        store.traversed(0,new SectionStore.Traversal() {
            public boolean exitsChanged(Section section,long mask) { before.run(); return false; }
            public void published(Section section) { after.accept(section); }
        });
    }

    private void assertReleased(int count) {
        assertEquals(0,scheduler.building());
        assertEquals(0,scheduler.readyToUpload());
        assertEquals(count,staged.size());
        for (var mesh : staged) {
            assertNotNull(mesh.drawCounts());
            assertSame(SectionMesh.NO_VERTICES,mesh.layers()[Layer.SOLID.ordinal()]);
        }
    }

    @Test void flushFailureSurvivesDiscardAndRetirementFailuresForTheWholeBatch() throws Exception {
        var rows = edits(3);
        var old = rows.stream().map(s -> s.mesh).toList();
        var flush = new IllegalStateException("flush");
        var discard = new AssertionError("discard");
        var retire = new IllegalArgumentException("retire");
        flushing = () -> { assertFalse(scheduler.drained()); throw flush; };
        discarding = () -> { throw discard; };
        retiring = slice -> { if (retired.size()==1) throw retire; };
        assertSame(flush,assertThrows(IllegalStateException.class,() -> scheduler.publishEdits(Inputs.frame(1,1,1))));
        assertEquals(List.of(discard,retire),List.of(flush.getSuppressed()));
        assertEquals(created,retired);
        assertEquals(old,rows.stream().map(s -> s.mesh).toList());
        for (Section s : rows) {
            assertEquals(0,s.inFlight);
            assertTrue(s.dirty && s.urgent);
        }
        assertFalse(scheduler.drained());
        assertEquals(3,scheduler.pending());
        assertEquals(3,counts.discarded);
        assertEquals(0,counts.build.count());
        assertEquals(0,counts.uploads);
        assertReleased(3);
    }

    @Test void failedUploadSettlesOnlyPoppedItemsAndLeavesLaterEditsQueued() throws Exception {
        var rows = edits(3);
        var failure = new IllegalStateException("upload");
        uploading = mesh -> { if (staged.size()==2) throw failure; };
        discarding = () -> { throw failure; }; // Self-suppression must not mask the original.
        assertSame(failure,assertThrows(IllegalStateException.class,() -> scheduler.publishEdits(Inputs.frame(1,1,1))));
        assertEquals(1,aborted);
        assertEquals(1,created.size());
        assertEquals(created,retired);
        assertEquals(1,scheduler.readyToUpload());
        assertEquals(1,scheduler.building());
        assertEquals(2,scheduler.pending());
        assertEquals(2,counts.discarded);
        assertTrue(rows.get(2).inFlight!=0);
        scheduler.beginFrame(Inputs.frame(1,1,1));
        assertFalse(rows.get(2).dirty);
        assertReleased(3);
    }

    @Test void notificationFailureKeepsTheInstalledPrefixAndRetiresOnlyUninstalledCandidates() throws Exception {
        var rows = edits(3);
        var old = rows.stream().map(s -> s.mesh).toList();
        var notification = new IllegalStateException("published");
        var retirement = new IllegalStateException("retire previous");
        traversal(() -> {},s -> {
            assertEquals(0,s.inFlight);
            assertTrue(s.captureAt!=0);
            if (s==rows.get(1)) throw notification;
        });
        retiring = slice -> { if (slice==old.get(1)) throw retirement; };
        assertSame(notification,assertThrows(IllegalStateException.class,
                () -> scheduler.publishEdits(Inputs.frame(1,1,1))));
        assertEquals(List.of(retirement),List.of(notification.getSuppressed()));
        assertEquals(List.of(old.get(0),old.get(1),created.get(2)),retired);
        assertEquals(List.of(created.get(0),created.get(1),old.get(2)),rows.stream().map(s -> s.mesh).toList());
        assertEquals(0,aborted);
        assertEquals(1,scheduler.pending());
        assertEquals(1,counts.discarded);
        assertEquals(2,counts.build.count());
        assertEquals(3,counts.uploads);
        assertEquals(3L*WORDS*4,counts.handoffBytes);
        assertReleased(3);
    }

    @Test void preflightFailurePreservesOldMeshAndDoesNotRecordAnAdmission() throws Exception {
        var s = edits(1).getFirst();
        var old = s.mesh;
        var generation = s.publication;
        var failure = new IllegalStateException("exits");
        traversal(() -> { throw failure; },ignored -> fail());
        assertSame(failure,assertThrows(IllegalStateException.class,() -> scheduler.publishEdits(Inputs.frame(1,1,1))));
        assertSame(old,s.mesh);
        assertEquals(generation,s.publication);
        assertEquals(0,s.connectivity);
        assertEquals(created,retired);
        assertEquals(0,counts.queued.count());
        assertEquals(1,scheduler.pending());
        assertReleased(1);
    }

    @Test void reentrantInvalidationBeforeAndAfterInstallationDoesNotLoseTheNextRevision() throws Exception {
        var rows = edits(2);
        var a = rows.getFirst();
        var b = rows.getLast();
        var oldA = a.mesh;
        var oldB = b.mesh;
        traversal(() -> { if (a.inFlight!=0 && a.revision==a.inFlight) scheduler.dirty(a,true); },
                s -> { assertSame(b,s); scheduler.dirty(s,true); });
        scheduler.publishEdits(Inputs.frame(1,1,1));
        assertSame(oldA,a.mesh);
        assertSame(created.getLast(),b.mesh);
        assertEquals(2,retired.size());
        assertTrue(retired.containsAll(List.of(created.getFirst(),oldB)));
        assertTrue(a.dirty && a.urgent && b.dirty && b.urgent);
        assertEquals(2,scheduler.pending());
        assertEquals(1,counts.discarded);
        assertEquals(1,counts.build.count());
        assertReleased(2);
    }

    @Test void fastAirNotificationFailureLeavesTheOldMeshRetiredAndTheEmptyResultCommitted() {
        var cleanup = new AssertionError("end capture");
        var input = new Inputs() {
            @Override public boolean finishAir(int x,int y,int z) { return true; }
            @Override public void endCapture() { throw cleanup; }
        };
        prepare(input);
        var s = store.find(0,0,0);
        var old = stub(SectionMesh.EMPTY);
        store.publish(s,SectionMesh.EMPTY,old);
        scheduler.dirty(s,true);
        var failure = new IllegalStateException("empty");
        traversal(() -> {},ignored -> { throw failure; });
        assertSame(failure,assertThrows(IllegalStateException.class,() -> advance(input)));
        assertArrayEquals(new Throwable[]{cleanup},failure.getSuppressed());
        assertNull(s.mesh);
        assertFalse(s.dirty);
        assertEquals(List.of(old),retired);
        assertEquals(1,counts.earlyAir);
        assertTrue(scheduler.drained());
    }

    @Test void closingDuringUploadSeparatesTheDetachedBatchFromTheRemainingQueue() throws Exception {
        var rows = edits(3);
        var old = rows.stream().map(s -> s.mesh).toList();
        uploading = mesh -> {
            scheduler.close();
            assertFalse(scheduler.drained());
        };
        scheduler.publishEdits(Inputs.frame(1,1,1));
        scheduler.close();
        assertEquals(1,aborted);
        assertEquals(created,retired);
        assertEquals(old,rows.stream().map(s -> s.mesh).toList());
        assertTrue(rows.stream().allMatch(s -> s.inFlight==0));
        assertEquals(3,counts.discarded);
        assertEquals(0,counts.uploads);
        assertTrue(scheduler.drained());
        assertReleased(1);
    }

    @Test void closeReturnsTicketsFromBothRunningAndNeverStartedJobs() throws Exception {
        var started = new CountDownLatch(1);
        var input = new Partial() {
            @Override public View capture(int x,int y,int z) { return super.capture(2,y,z); }
        };
        input.onBuild = () -> {
            started.countDown();
            try { new CountDownLatch(1).await(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        };
        prepare(input);
        for (int x=0; x<3; x++) scheduler.dirty(store.find(x,0,0),true);
        advance(input);
        assertTrue(started.await(3,TimeUnit.SECONDS));
        assertEquals(3,scheduler.building());
        scheduler.close();
        assertTrue(scheduler.drained());
        assertEquals(1,counts.discarded);
        for (int x=0; x<3; x++) assertEquals(0,store.find(x,0,0).inFlight);
    }

    @Test void unloadAndClearDetachEverySliceEvenWhenRetireFails() {
        var f = Inputs.frame(0,0,0);
        var two = new FrameInput(0,0,0,0,0,64,4,0,2,true,f.view(),f.projection(),f.rotation(),2,3,true,false);
        var input = new Inputs() {
            @Override public boolean loaded(int x,int z) { return z==0 && x>=0 && x<3; }
        };
        store.synchronize(two,input);
        var rows = new ArrayList<Section>();
        var meshes = new ArrayList<Slice>();
        for (int x=0; x<3; x++) for (int y=0; y<2; y++) {
            var s = store.find(x,y,0);
            var mesh = stub(SectionMesh.EMPTY);
            rows.add(s);
            meshes.add(mesh);
            store.publish(s,SectionMesh.EMPTY,mesh);
        }
        store.queries().publish();
        retiring = slice -> {
            assertFalse(rows.get(meshes.indexOf(slice)).alive);
            throw new IllegalStateException("retire " + retired.size());
        };
        int version = store.changes();
        var unloaded = assertThrows(IllegalStateException.class,() -> store.unload(0,0));
        assertEquals("retire 1",unloaded.getMessage());
        assertEquals(1,unloaded.getSuppressed().length);
        assertNotEquals(version,store.changes());
        assertEquals(4,store.size());
        assertFalse(store.queries().compiled(0,1,0));
        var cleared = assertThrows(IllegalStateException.class,store::clear);
        assertEquals("retire 3",cleared.getMessage());
        assertEquals(3,cleared.getSuppressed().length);
        store.clear();
        assertEquals(0,store.size());
        assertTrue(rows.stream().allMatch(s -> !s.alive && s.mesh==null));
        assertEquals(meshes,retired);
    }

    @Test void movingAwayFinishesTheColumnSwapBeforeReportingRetirementFailure() throws Exception {
        var rows = edits(3);
        scheduler.close();
        retiring = slice -> { throw new IllegalStateException("retire"); };
        var moved = Inputs.frame(256,1,1);
        var input = new Inputs() {
            @Override public boolean loaded(int x,int z) { return x==16 && z==0; }
        };
        var failure = assertThrows(IllegalStateException.class,() -> store.synchronize(moved,input));
        assertEquals(2,failure.getSuppressed().length);
        assertTrue(rows.stream().allMatch(s -> !s.alive && s.mesh==null));
        assertEquals(3,retired.size());
        assertEquals(1,store.size());
        assertNotNull(store.find(16,0,0));
        assertFalse(store.synchronize(moved,input));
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

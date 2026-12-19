package com.haikalat.host.renderer.terrain.schedule;

import com.haikalat.host.renderer.api.input.BorderInput;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.terrain.mesh.BorderMesh;
import com.haikalat.host.renderer.terrain.mesh.SectionBuilder;
import com.haikalat.host.renderer.terrain.mesh.MeshExchange;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.section.Section;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.upload.TerrainArena;
import com.haikalat.host.renderer.terrain.upload.SectionUploader;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;
import com.kaleblangley.haikalat.gpu.transfer.UploadBudget;

import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadPoolExecutor;

/** The owner thread captures inputs and publishes the GPU result. Workers return immutable CPU meshes. */
public final class BuildScheduler implements AutoCloseable {
    private record Result(Section section, long ticket, SectionMesh mesh, long captureStart, long enqueued,
                          long started, long finished, BorderMesh next, Throwable error) {}
    private record Job(BuildScheduler owner, Section section, long ticket, long captureStart, long enqueued,
                       SectionInput.Snapshot snapshot, BorderMesh previous, int changes, BorderMesh next,
                       long sequence, long rank, boolean playerEdit) implements Runnable, Comparable<Job> {
        @Override public void run() { owner.build(this); }
        @Override public int compareTo(Job other) {
            int order=Long.compare(rank,other.rank);
            return order!=0 ? order : Long.compare(sequence,other.sequence);
        }
    }
    private final Result[] batch = new Result[128];
    private final long[] uploadStart = new long[batch.length];
    private final TerrainArena.Slice[] slices = new TerrainArena.Slice[128];
    private final ConcurrentLinkedQueue<Result> results = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Result> edits = new ConcurrentLinkedQueue<>();
    private final ReadySections queue = new ReadySections();
    private final ObjectLinkedOpenHashSet<Section> waiting = new ObjectLinkedOpenHashSet<>();
    private final ThreadLocal<SectionBuilder> builders;
    private final MeshExchange exchange;
    private final int workers;
    private final ThreadPoolExecutor pool;
    private final SectionStore store;
    private final VisibleSections visible;
    private final SectionUploader arena;
    private final Counters counters;
    private int inFlight;
    private double buildNs = 1_000_000, bytesPerMesh = 96*1024, uploadNs = 80_000;
    private final AdmissionWindow window = new AdmissionWindow();
    private static final long UPLOAD_NS = 1_000_000L;
    private long transferNanos;
    private UploadBudget budget;
    private int uploaded;
    private long uploadedBytes;
    private Section.Arrival arriving;
    private long retry, sequence;
    private volatile boolean closed;

    public BuildScheduler(SectionStore store, VisibleSections visible, SectionUploader arena, Counters counters, RenderOptions.Terrain options) {
        this.store = store;
        this.visible = visible;
        this.arena = arena;
        this.counters = counters;
        this.workers = options.meshWorkers();
        this.exchange = new MeshExchange(workers);
        this.builders = ThreadLocal.withInitial(() -> new SectionBuilder(options.compact(), options.gpuCull(), exchange));
        pool = new ThreadPoolExecutor(workers,workers,0,TimeUnit.MILLISECONDS,
                new PriorityBlockingQueue<>(workers*4),Thread.ofPlatform().daemon().name("Host-mesh-",0).factory());
    }

    public void dirty(Section s, boolean player) {
        // A local edit or unknown change supersedes any partial repair.
        s.clearBorder();
        invalidate(s,player);
    }

    public void relight(Section s, int x, int z) {
        int column = BorderInput.column(x-s.x,z-s.z);
        if ((s.awaitingColumns & column) != 0) repair(s,column);
        else dirty(s,false);
    }

    private void repair(Section s, int column) {
        if ((s.awaitingColumns & column) == 0 || (s.borderChanges & column) != 0) return;
        s.borderChanges |= column;
        // Let a first mesh finish. Publication will queue a single follow-up for the whole wave.
        if (s.inFlight == 0) invalidate(s,false);
    }

    private void invalidate(Section s, boolean player) {
        // Sky and block lighting can report the same 3x3x3 region many times in one tick.
        // A queued revision already owns this invalidation unless its priority or eligibility changed.
        if (s.dirty && !player && s.inFlight != s.revision &&
                (s.blockedAt == 0 || s.lastMissingNeighbor() && !s.neighborsArrived() || s.queuedRow >= 0)) return;
        boolean wasDirty = s.dirty;
        boolean promote = player && !s.urgent;
        // Invalidate any in-progress connectivity proof with its snapshot.
        if (!s.compiled && s.inFlight==s.revision) store.connectivity(s,0);
        s.mark(player, System.nanoTime());
        if (!wasDirty) visible.dirtyChanged(s);
        if (s.row < 0 || s.inFlight != 0) return;
        // A lighting notification also marks neighbours dirty, often many times in the same tick.
        if (!wasDirty || (s.blockedAt != 0 && waiting.remove(s))) offer(s);
        else if (promote && queue.remove(s)) offer(s);
    }

    /** A column just outside the view can unblock visible work without changing visibility. */
    public void loaded(int x, int z) {
        long now = System.nanoTime();
        for (int dz=-1; dz<=1; dz++) for (int dx=-1; dx<=1; dx++) {
            if ((dx|dz)==0) continue;
            int column = BorderInput.column(dx,dz);
            store.visitColumn(x-dx,z-dz,s -> {
                repair(s,column);
                wake(s,column,now);
            });
        }
        if (!waiting.isEmpty() || !queue.isEmpty()) store.visitColumn(x,z,s -> wake(s,0,now));
    }

    private void wake(Section s, int direction, long now) {
        if (s.blockedAt == 0 || !s.dirty || s.inFlight != 0) return;
        if (direction!=0 && s.lastMissingNeighbor()) {
            if (!s.missingNeighbor(direction)) return;
            if (arriving==null) arriving=new Section.Arrival();
            s.columnArrived(direction,now,arriving);
            if (!s.neighborsArrived()) return;
        }
        // A light invalidation or the retry window may already have queued this section
        // before its last column arrived. Change lanes only after removing it.
        if (waiting.remove(s) || (s.neighborsArrived() && ReadySections.priority(s)<s.priority && queue.remove(s))) offer(s);
    }

    private void offer(Section s) {
        if (!s.alive || !s.dirty || s.inFlight != 0 || s.row < 0) return;
        if (s.markedAt == 0) s.markedAt = System.nanoTime();
        queue.add(s);
    }

    /** Publish completed connectivity before selecting this view. Newly opened
     * passages can then enqueue their first visible sections without another frame. */
    public void beginFrame(FrameInput f) {
        budget=null;
        uploaded=0;
        uploadedBytes=transferNanos=0;
        publish(f,false);
    }

    public void update(FrameInput f, SectionInput source, boolean reorder) {
        long start=System.nanoTime();
        if (arriving!=null) {
            arriving.scheduled(counters.frameStart,start);
            arriving=null;
        }
        window.frame(start, f.sectionX(), f.sectionZ());
        int from = visible.takeChangedRows();
        if (reorder && from == Integer.MAX_VALUE) from = 0;
        if (from != Integer.MAX_VALUE) {
            queue.truncate(from);
            // Row indices change with the camera. Dependency waits belong to sections,
            // not rows. A turn must not retry every missing column in the view.
            for (var it = waiting.iterator(); it.hasNext();) {
                Section s = it.next();
                if (!s.alive || s.row < 0 || !s.dirty) it.remove();
                else if (s.lastMissingNeighbor() && near(s,f)) {
                    it.remove();
                    if (s.row < from) offer(s);
                }
            }
            for (int row = visible.nextDirty(from); row >= 0; row = visible.nextDirty(row+1)) {
                Section s = visible.get(row);
                if (s.blockedAt == 0 || !waiting.contains(s)) offer(s);
            }
        }
        if (!waiting.isEmpty() && start >= retry) {
            // Safety net for sources that become ready without a column or lighting notification.
            retry = start + 25_000_000L;
            int attempts = Math.min(256, waiting.size());
            for (int i = 0; i < attempts; i++) offer(waiting.removeFirst());
        }
        if (queue.isEmpty()) return;
        int admissions = available();
        if (admissions > 0) admit(source, f, admissions);
    }

    private int available() {
        return window.available(workers,buildNs,inFlight,readyToUpload());
    }

    private void admit(SectionInput source, FrameInput f, int admissions) {
        // Bound actual worker jobs, not air, stale tickets or unavailable neighbours.
        // A refill shares this limit so it cannot create a second full burst of uploads.
        var planned = uploadBudget();
        boolean saturated = transferNanos >= UPLOAD_NS || uploaded >= planned.maxRequests()
                || uploadedBytes >= planned.maxBytes() || !results.isEmpty() || !edits.isEmpty();
        int remaining = window.captureLimit(workers,planned,bytesPerMesh,saturated,queue.readyHoles());
        long deadline = System.nanoTime() + 1_000_000L;
        source.beginCapture();
        try {
            int inspected = 0;
            boolean refilled=false;
            while (remaining > 0 && !queue.isEmpty() && inspected < 4096) {
                if (inspected >= 8 && System.nanoTime() >= deadline) break;
                if (admissions == 0) {
                    // During capture fast workers may finish their entire wave.
                    // Refill once inside the same capture scope and deadline.
                    if (refilled || System.nanoTime() >= deadline || (admissions=available()) == 0) break;
                    refilled=true;
                }
                inspected++;
                Section s = queue.poll();
                if (!s.alive || s.row < 0 || !s.dirty || s.inFlight != 0) continue;
                if (source.finishAir(s.x,s.y,s.z)) {
                    s.clearBorder();
                    store.publish(s,SectionMesh.EMPTY,null);
                    counters.emptySections++;
                    counters.earlyAir++;
                    continue;
                }
                boolean lit = source.lightReady(s.x,s.y,s.z);
                // Reuse normal neighbor notifications. Only a distant first build
                // can wait here. Edits and already complete inputs go straight through.
                boolean partial = source instanceof BorderInput;
                long edge = partial && !s.compiled && !s.urgent ? window.edgeDeadline(s.markedAt) : 0;
                int missing = lit && (!partial || edge != 0) ? missingColumns(source,s,f,partial) : 0;
                if (!lit || missing != 0) {
                    long now = System.nanoTime();
                    if (missing != 0 && edge != 0 && (retry == 0 || retry - now <= 0 || edge - retry < 0))
                        retry = edge;
                    s.blocked(now, missing);
                    waiting.add(s);
                    continue;
                }
                long ticket = s.inFlight = s.revision;
                // Additional geometry acquisition can call a mod and mark this very section again.
                SectionInput.Snapshot snapshot;
                long captureStart = System.nanoTime();
                try {
                    snapshot = source.capture(s.x,s.y,s.z);
                } catch (RuntimeException | Error failure) {
                    s.inFlight = 0;
                    offer(s);
                    throw failure;
                }
                if (!s.current(ticket)) {
                    s.inFlight = 0;
                    offer(s);
                    continue;
                }
                if (snapshot == null) {
                    s.clearBorder();
                    store.publish(s,SectionMesh.EMPTY,null);
                    counters.emptySections++;
                    continue;
                }
                if (!s.compiled && s.connectivity!=SectionMesh.OPEN
                        && source.openAtCapture(s.x,s.y,s.z,SectionMesh.FLOOD_THRESHOLD)) {
                    store.connectivity(s,SectionMesh.OPEN);
                    counters.earlyConnectivity++;
                }
                inFlight++;
                admissions--;
                remaining--;
                long order=sequence++;
                if (refilled) counters.extraAdmissions++;
                int absent = snapshot instanceof BorderInput.View view ? view.missingColumns() : 0;
                // A newly unloaded column invalidates the saved footprint. Do a fresh capture's
                // full build in that case, never splice ranges from a different neighborhood.
                if (s.border != null && (absent & ~s.border.missing) != 0) s.clearBorder();
                int changes = s.border == null ? 0 : s.borderChanges | (s.border.missing & ~absent);
                s.awaitingColumns = absent;
                s.borderChanges = 0;
                pool.execute(new Job(this,s,ticket,captureStart,System.nanoTime(),snapshot,s.border,changes,
                        absent == 0 ? null : new BorderMesh(absent),
                        order,ReadySections.rank(order,workers,s.priority),s.urgent));
            }
        } finally {
            source.endCapture();
        }
    }

    private static boolean near(Section s, FrameInput frame) {
        return s.distance(frame.x(),frame.y(),frame.z()) <= 576;
    }

    private static int missingColumns(SectionInput input, Section s, FrameInput frame, boolean partial) {
        if (near(s,frame)) return 0;
        int mask = (input.loaded(s.x-1,s.z) ? 0 : BorderInput.column(-1,0))
                | (input.loaded(s.x+1,s.z) ? 0 : BorderInput.column(1,0))
                | (input.loaded(s.x,s.z-1) ? 0 : BorderInput.column(0,-1))
                | (input.loaded(s.x,s.z+1) ? 0 : BorderInput.column(0,1));
        if (mask != 0 || !partial) return mask;
        for (int dz=-1; dz<=1; dz+=2) for (int dx=-1; dx<=1; dx+=2) {
            int x = s.x + dx, z = s.z + dz;
            if (!input.loaded(x,z) && expectsCorner(x-frame.sectionX(),z-frame.sectionZ(),frame.radius()))
                mask |= BorderInput.column(dx,dz);
        }
        return mask;
    }

    // A corner outside even the one-column halo can stay absent indefinitely.
    // Only wait if the corner or one of its cardinal neighbors is in the view disk.
    static boolean expectsCorner(int x, int z, int radius) {
        int a = Math.max(0, Math.abs(x)-1), b = Math.max(0, Math.abs(z)-1);
        int u = Math.min(a,b), v = Math.max(0, Math.max(a,b)-1);
        return u*u + v*v < radius*radius;
    }

    private void build(Job job) {
        var completed = job.playerEdit ? edits : results;
        long start = System.nanoTime();
        Section s = job.section;
        try {
            var mesh = builders.get().build(job.snapshot,s.x,s.y,s.z,
                    () -> closed || s.revision != job.ticket || Thread.currentThread().isInterrupted(),
                    job.previous,job.changes,job.next);
            long finished = System.nanoTime();
            completed.add(new Result(s,job.ticket,mesh,job.captureStart,job.enqueued,start,finished,job.next,null));
        } catch (Throwable error) {
            completed.add(new Result(s,job.ticket,null,0,0,0,0,null,error));
        }
    }

    private UploadBudget uploadBudget() {
        if (budget==null) {
            // Keep the normal batch within one mapped slot. The oversized first-result
            // exception below always lets a large mesh progress.
            int limit = Math.clamp((int)(UPLOAD_NS / uploadNs), 8, window.baseLimit(workers) * 2);
            budget = new UploadBudget(limit,Math.clamp((long)(limit*bytesPerMesh),1L<<20,4L<<20));
        }
        return budget;
    }

    /** Ordinary completions join the next frame's batch. Only player edits may
     * upload again before drawing, still within the original shared budget. */
    public void publishEdits(FrameInput f) {
        publish(f,true);
    }

    private void publish(FrameInput f, boolean editsOnly) {
        if (transferNanos >= UPLOAD_NS || edits.isEmpty() && (editsOnly || results.isEmpty())) return;
        var budget = uploadBudget();
        if (uploaded>=budget.maxRequests() || uploadedBytes>=budget.maxBytes()) return;
        int done = 0, published = 0;
        long bytes = 0, start = System.nanoTime();
        try {
            while (uploaded+done < budget.maxRequests()) {
                // Only the owner removes entries. Keep the chosen queue through
                // the budget check even if a worker finishes another edit.
                var completed = editsOnly || !edits.isEmpty() ? edits : results;
                Result result = completed.peek();
                if (result == null) break;
                int size = result.mesh == null || result.mesh.unchanged() ? 0 : result.mesh.bytes();
                // The first valid result may exceed the byte budget. Otherwise one
                // unusually large mod mesh could permanently block the queue.
                if (uploaded+done!=0 && (uploadedBytes+bytes+size>budget.maxBytes()
                        || transferNanos+System.nanoTime()-start>=UPLOAD_NS)) break;
                completed.remove();
                inFlight--;
                Section s = result.section;
                if (!s.current(result.ticket) || result.mesh == null) {
                    exchange.release(result.mesh);
                    boolean active = s.current(result.ticket);
                    if (s.inFlight == result.ticket) s.inFlight = 0;
                    offer(s);
                    counters.discarded++;
                    if (active && result.error != null) {
                        throw new IllegalStateException("Mesh build failed at "+s.x+","+s.y+","+s.z, result.error);
                    }
                    continue;
                }
                if (result.mesh.unchanged()) {
                    // Consume the ticket and its new dependencies without replacing the
                    // live slice, sort order, first-draw time or indirect table rows.
                    account(result,System.nanoTime());
                    s.finishBuild();
                    visible.dirtyChanged(s);
                    s.border = result.next;
                    if (s.borderChanges != 0) invalidate(s,false);
                    exchange.release(result.mesh);
                    continue;
                }
                bytes += size;
                int index = done++;
                batch[index] = result;
                uploadStart[index] = System.nanoTime();
                slices[index] = size == 0 && s.mesh == null ? null : arena.upload(result.mesh,s.mesh,(float)(f.x() - s.x*16),
                        (float)(f.y() - s.y*16),(float)(f.z() - s.z*16));
            }
            if (done == 0) return;
            arena.flush();
            // Only expose ranges once all merged transfers completed successfully.
            for (; published < done; published++) {
                var result = batch[published];
                if (result.section.current(result.ticket)) {
                    account(result, uploadStart[published]);
                    Section s = result.section;
                    boolean patch = s.border != null;
                    long first = s.readyAt;
                    store.publish(s, result.mesh, slices[published]);
                    // A correction is not another first submission. Preserve an initial mesh
                    // still waiting for its first visible frame.
                    if (patch) s.readyAt = s.mesh == null ? 0 : first;
                    else s.captureAt = result.captureStart;
                    s.border = result.next;
                    if (s.borderChanges != 0) invalidate(s,false);
                    if (counters.frameStart!=0 && result.captureStart>=counters.frameStart) counters.sameFrameMeshes++;
                } else {
                    retry(result, slices[published]);
                }
            }
        } finally {
            // Neither staging bytes nor tickets can survive a failed transfer.
            if (published < done) arena.discardPending();
            for (int i=0; i<done; i++) {
                if (i>=published) retry(batch[i],slices[i]);
                slices[i]=null;
                long transferred = exchange.release(batch[i].mesh);
                if (i < published) counters.handoffBytes += transferred;
                batch[i]=null;
            }
        }
        if (done > 0) {
            long cost = System.nanoTime()-start;
            uploaded+=done;
            uploadedBytes+=bytes;
            transferNanos+=cost;
            // One driver stall shouldn't throttle the next several dozen frames.
            uploadNs += (Math.min(cost/(double)done, UPLOAD_NS/4.0) - uploadNs)*.125;
            counters.uploadBatch.add(cost);
            counters.uploads += done;
            counters.bytes += bytes;
        }
    }

    private void retry(Result result, TerrainArena.Slice slice) {
        var section = result.section;
        if (section.inFlight == result.ticket) {
            section.inFlight = 0;
            // A failed transfer did not publish the replacement. Repair from the live version again.
            if (section.border != null) section.borderChanges |= section.border.missing;
        }
        offer(section);
        counters.discarded++;
        arena.retire(slice);
    }

    private void account(Result result, long uploadStart) {
        Section s = result.section;
        // Only accepted tickets contribute. The dependency interval includes retry latency.
        long firstCheck = s.blockedAt == 0 ? result.captureStart : s.blockedAt;
        counters.queued.add(result.started - s.markedAt);
        counters.admission.add(firstCheck - s.markedAt);
        long blocked = result.captureStart - firstCheck;
        long light = s.lightWait(result.captureStart);
        long gap = s.retryWindow(result.captureStart);
        counters.dependencies.add(blocked);
        counters.blockedThrough.add(blocked - gap);
        counters.retryWindow.add(gap);
        if (s.lastMissingNeighbor()) {
            counters.lastNeighborCheck.add(gap);
            long delay = s.notificationDelay(result.captureStart);
            if (delay >= 0) {
                long frame = s.beforeFrame(result.captureStart);
                long queue = s.afterSchedule(result.captureStart);
                counters.notificationLag.add(delay);
                counters.awaitHostFrame.add(frame);
                counters.beforeScheduler.add(delay - frame - queue);
                counters.schedulerWait.add(queue);
            }
        }
        counters.lightWait.add(light);
        counters.neighborWait.add(blocked - light);
        counters.capture.add(result.enqueued - result.captureStart);
        counters.executor.add(result.started - result.enqueued);
        long build = result.finished - result.started;
        counters.build.add(build);
        if (s.border != null) {
            counters.borderPatch.add(build);
            if (!result.mesh.unchanged()) counters.borderVertexBytes += result.mesh.bytes();
        }
        else if (result.next != null) counters.provisionalBuild.add(build);
        counters.publishWait.add(uploadStart - result.finished);
        buildNs += (build - buildNs) * .0625;
        if (!result.mesh.unchanged()) bytesPerMesh += (result.mesh.bytes() - bytesPerMesh) * .0625;
    }

    public int building() { return inFlight; }
    public int readyToUpload() { return results.size() + edits.size(); }
    public int idleWorkers() { return workers-pool.getActiveCount(); }
    public int pending() { return queue.size() + waiting.size(); }
    /** An empty executor does not imply visible sections waiting for light or columns are ready. */
    public boolean drained() { return inFlight == 0 && queue.isEmpty() && waiting.isEmpty(); }

    @Override public void close() {
        closed = true;
        pool.shutdownNow();
        try {
            if (!pool.awaitTermination(10, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out retiring mesh workers");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted releasing mesh workers",e);
        }
        queue.clear();
        waiting.clear();
        results.clear();
        edits.clear();
    }
}

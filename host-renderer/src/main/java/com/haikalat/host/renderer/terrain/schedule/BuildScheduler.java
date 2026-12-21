package com.haikalat.host.renderer.terrain.schedule;

import com.haikalat.host.renderer.api.input.BorderInput;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.EditInput;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.terrain.mesh.BorderMesh;
import com.haikalat.host.renderer.terrain.mesh.EditRows;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadPoolExecutor;
import static com.haikalat.host.renderer.terrain.lifecycle.TerrainFailures.append;
import static com.haikalat.host.renderer.terrain.lifecycle.TerrainFailures.rethrow;

/** The owner thread captures inputs and publishes the GPU result. Workers return immutable CPU meshes. */
public final class BuildScheduler implements AutoCloseable {
    private record Result(Section section, long ticket, SectionMesh mesh, long captureStart, long enqueued,
                          long started, long finished, BorderMesh next, int reusedRows, Throwable error) {}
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
    private final boolean[] installed = new boolean[batch.length];
    private boolean publishing;
    private final ConcurrentLinkedQueue<Result> results = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Result> edits = new ConcurrentLinkedQueue<>();
    private final ReadySections queue = new ReadySections();
    private final ObjectLinkedOpenHashSet<Section> waiting = new ObjectLinkedOpenHashSet<>();
    private final ThreadLocal<SectionBuilder> builders;
    private final MeshExchange exchange;
    private final EditRows.Cache editCache=new EditRows.Cache();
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
    // Dequeue work includes discarded tickets and unchanged repairs. It must not
    // consume the first real upload's byte exception or bias the upload estimator.
    private int dequeued;
    private long transferNanos;
    private UploadBudget budget;
    private int uploaded;
    private int consecutiveEdits;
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
        if (!s.alive || !s.dirty || s.inFlight != 0 || s.row < 0 || closed) return;
        if (s.markedAt == 0) s.markedAt = System.nanoTime();
        queue.add(s);
    }

    private Throwable requeue(Section s, Throwable failure) {
        try {
            offer(s);
            return failure;
        } catch (RuntimeException | Error cleanup) {
            return append(failure,cleanup);
        }
    }

    /** Publish completed connectivity before selecting this view. Newly opened
     * passages can then enqueue their first visible sections without another frame. */
    public void beginFrame(FrameInput f) {
        if (publishing) throw new IllegalStateException("Nested terrain publication");
        budget=null;
        uploaded=0;
        dequeued=0;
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
        HashSet<Section> retried = null;
        ArrayList<Section> deferred = null;
        Throwable first = null;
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
                long ticket = 0;
                boolean open;
                int absent;
                BorderMesh previous;
                try {
                    boolean air = source.finishAir(s.x,s.y,s.z);
                    if (closed || !s.alive || !air && !readyToCapture(source,s,f)) continue;
                    ticket = s.inFlight = s.revision;
                    long captureStart = System.nanoTime();
                    var snapshot = air ? null : s.urgent && s.border==null
                            ? source.captureEdit(s.x,s.y,s.z) : source.capture(s.x,s.y,s.z);
                    if (snapshot instanceof EditInput edit) {
                        int parts=edit.capturedParts();
                        if (parts==1) counters.interiorCaptures++;
                        if (parts>1 && parts<27) counters.partialCaptures++;
                        counters.skippedCaptureParts+=27-parts;
                    }
                    if (snapshot == null && capturing(s,ticket)) {
                        boolean affected = store.affectsTraversal(s,SectionMesh.OPEN);
                        if (capturing(s,ticket)) {
                            var old = store.install(s,SectionMesh.EMPTY,null,affected);
                            s.clearBorder();
                            s.captureAt = 0;
                            counters.emptySections++;
                            if (air) counters.earlyAir++;
                            store.afterInstall(s,old);
                            continue;
                        }
                    }
                    open = !s.compiled && s.connectivity!=SectionMesh.OPEN && capturing(s,ticket)
                            && source.openAtCapture(s.x,s.y,s.z,SectionMesh.FLOOD_THRESHOLD);
                    absent = snapshot instanceof BorderInput.View view && capturing(s,ticket) ? view.missingColumns() : 0;
                    if (!capturing(s,ticket)) {
                        if (s.inFlight == ticket) s.inFlight = 0;
                        if (closed) break;
                        // A synchronous hook can dirty its own snapshot. Allow one immediate
                        // retry per section, then let the rest of the queue make progress.
                        if (retried == null) retried = new HashSet<>();
                        if (retried.add(s)) offer(s);
                        else {
                            if (deferred == null) deferred = new ArrayList<>();
                            deferred.add(s);
                        }
                        continue;
                    }
                    // A newly unloaded column requires a full build. Keep the old repair
                    // footprint intact until the executor accepts its replacement.
                    previous = s.border;
                    if (previous != null && (absent & ~previous.missing) != 0) previous = null;
                    int changes = previous == null ? 0 : s.borderChanges | (previous.missing & ~absent);
                    pool.execute(new Job(this,s,ticket,captureStart,System.nanoTime(),snapshot,previous,changes,
                            absent == 0 ? null : new BorderMesh(absent),
                            sequence,ReadySections.rank(sequence,workers,s.priority),s.urgent));
                } catch (RuntimeException | Error failure) {
                    if (ticket != 0 && s.inFlight == ticket) s.inFlight = 0;
                    requeue(s,failure);
                    throw failure;
                }
                // Workers can finish immediately, but only this thread consumes results.
                inFlight++;
                admissions--;
                remaining--;
                sequence++;
                if (refilled) counters.extraAdmissions++;
                s.border = previous;
                s.awaitingColumns = absent;
                s.borderChanges = 0;
                if (open) {
                    store.connectivity(s,SectionMesh.OPEN);
                    counters.earlyConnectivity++;
                }
            }
        } catch (RuntimeException | Error failure) {
            first = failure;
        }
        try {
            source.endCapture();
        } catch (RuntimeException | Error cleanup) {
            first = append(first,cleanup);
        }
        if (deferred != null) for (Section s : deferred) first = requeue(s,first);
        rethrow(first);
    }

    // A capture hook may close the world, unload the column, or dirty this section.
    private boolean capturing(Section s,long ticket) {
        return !closed && s.current(ticket);
    }

    private boolean readyToCapture(SectionInput source,Section s,FrameInput f) {
        boolean lit = source.lightReady(s.x,s.y,s.z);
        // Only a distant first build can wait for neighbors. Edits and complete
        // inputs go straight through.
        boolean partial = source instanceof BorderInput;
        long edge = partial && !s.compiled && !s.urgent ? window.edgeDeadline(s.markedAt) : 0;
        int missing = lit && (!partial || edge != 0) ? missingColumns(source,s,f,partial) : 0;
        if (closed || !s.alive) return false;
        if (lit && missing == 0) return true;
        long now = System.nanoTime();
        if (missing != 0 && edge != 0 && (retry == 0 || retry - now <= 0 || edge - retry < 0))
            retry = edge;
        s.blocked(now, missing);
        waiting.add(s);
        return false;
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
            long key=Cell.section(s.x,s.y,s.z);
            EditRows rows=job.playerEdit && job.previous==null && job.next==null
                    && job.snapshot instanceof EditInput input && input.editGeneration()!=null
                    ? editCache.take(key) : null;
            var mesh = builders.get().build(job.snapshot,s.x,s.y,s.z,
                    () -> closed || s.revision != job.ticket || Thread.currentThread().isInterrupted(),
                    job.previous,job.changes,job.next,rows);
            int reused=rows==null ? 0 : rows.reused();
            if (mesh!=null && rows!=null) editCache.put(key,rows);
            long finished = System.nanoTime();
            completed.add(new Result(s,job.ticket,mesh,job.captureStart,job.enqueued,start,finished,job.next,reused,null));
        } catch (Throwable error) {
            completed.add(new Result(s,job.ticket,null,0,0,0,0,null,0,error));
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
        if (publishing) throw new IllegalStateException("Nested terrain publication");
        if (closed || transferNanos >= UPLOAD_NS || edits.isEmpty() && (editsOnly || results.isEmpty())) return;
        var budget = uploadBudget();
        if (uploaded>=budget.maxRequests() || uploadedBytes>=budget.maxBytes() || dequeued>=budget.maxRequests()*2) return;
        publishing = true;
        long start = System.nanoTime();
        try {
            publishBatch(f,editsOnly,budget,start);
        } finally {
            // Even a batch without any GPU writes spent render-thread time.
            transferNanos+=System.nanoTime()-start;
            publishing = false;
        }
    }

    private static int uploadSize(Result result) {
        return result.mesh == null || result.mesh.unchanged() ? 0 : result.mesh.bytes();
    }

    private void publishBatch(FrameInput f, boolean editsOnly, UploadBudget budget, long start) {
        int done = 0;
        long bytes = 0;
        boolean flushed = false;
        Throwable failure = null;
        try {
            while (!closed && uploaded+done < budget.maxRequests() && dequeued < budget.maxRequests()*2) {
                // Only the owner removes entries. Keep the chosen queue through
                // the budget check even if a worker finishes another edit.
                boolean editReady = editsOnly || !edits.isEmpty();
                boolean competing = !editsOnly && editReady && !results.isEmpty();
                var completed = editReady && (!competing || consecutiveEdits < ReadySections.BURST) ? edits : results;
                Result result = completed.peek();
                if (result == null) break;
                if (dequeued!=0 && transferNanos+System.nanoTime()-start>=UPLOAD_NS) break;
                int size = uploadSize(result);
                if (uploaded+done!=0) {
                    long left = budget.maxBytes()-uploadedBytes-bytes;
                    if (size>left) {
                        if (editsOnly) break;
                        // Only a frame's first result may exceed its byte budget.
                        // Preserve that turn and use any space left for the other head.
                        if (completed==results) {
                            competing = true;
                            consecutiveEdits = ReadySections.BURST;
                        }
                        completed = completed==results ? edits : results;
                        result = completed.peek();
                        if (result==null) break;
                        size = uploadSize(result);
                        if (size>left) break;
                    }
                }
                completed.remove();
                dequeued++;
                if (!editsOnly) consecutiveEdits = completed==edits && competing
                        ? Math.min(ReadySections.BURST,consecutiveEdits+1) : 0;
                inFlight--;
                Section s = result.section;
                if (!s.current(result.ticket) || result.mesh == null || result.mesh.unchanged()) {
                    finishWithoutUpload(result);
                    continue;
                }
                bytes += size;
                int index = done++;
                batch[index] = result;
                uploadStart[index] = System.nanoTime();
                float dx=(float)(f.x()-s.x*16), dy=(float)(f.y()-s.y*16), dz=(float)(f.z()-s.z*16);
                slices[index] = size == 0 && s.mesh == null ? null
                        : completed==edits ? arena.uploadEdit(result.mesh,s.mesh,dx,dy,dz)
                        : arena.upload(result.mesh,s.mesh,dx,dy,dz);
            }
            if (done == 0) return;
            if (!closed) {
                arena.flush();
                flushed = true;
                for (int i=0; i<done; i++) install(i);
            }
        } catch (RuntimeException | Error error) {
            failure = error;
        }
        if (!flushed && done != 0) {
            try {
                arena.discardPending();
            } catch (RuntimeException | Error error) {
                failure = append(failure,error);
            }
        }
        for (int i=0; i<done; i++) {
            failure = settle(batch[i],slices[i],installed[i],flushed,failure);
            installed[i] = false;
            slices[i] = null;
            batch[i] = null;
        }
        if (flushed) {
            // Charge every flushed range, even if a callback invalidated its ticket.
            long cost = System.nanoTime()-start;
            uploaded+=done;
            uploadedBytes+=bytes;
            uploadNs += (Math.min(cost/(double)done, UPLOAD_NS/4.0) - uploadNs)*.125;
            counters.uploadBatch.add(cost);
            counters.uploads += done;
            counters.bytes += bytes;
        }
        rethrow(failure);
    }

    private void install(int index) {
        Result result = batch[index];
        Section s = result.section;
        if (!capturing(s,result.ticket)) return;
        boolean affected = store.affectsTraversal(s,result.mesh.connectivity());
        if (!capturing(s,result.ticket)) return;

        account(result,uploadStart[index]);
        boolean patch = s.border != null;
        long first = s.readyAt;
        var old = store.install(s,result.mesh,slices[index],affected);
        installed[index] = true;
        // Callbacks must observe the final dependencies and first-draw metadata.
        // In particular, a callback's dirty() must be able to clear the new border.
        if (patch) s.readyAt = s.mesh == null ? 0 : first;
        else s.captureAt = result.captureStart;
        s.border = result.next;
        if (counters.frameStart!=0 && result.captureStart>=counters.frameStart) counters.sameFrameMeshes++;
        Throwable failure = null;
        try {
            store.afterInstall(s,old);
        } catch (RuntimeException | Error error) {
            failure = error;
        }
        if (!closed && s.borderChanges != 0) {
            try {
                invalidate(s,false);
            } catch (RuntimeException | Error error) {
                failure = append(failure,error);
            }
        }
        rethrow(failure);
    }

    private void finishWithoutUpload(Result result) {
        Section s = result.section;
        boolean accepted = false;
        Throwable failure = null;
        try {
            if (s.current(result.ticket)) {
                if (result.error != null)
                    throw new IllegalStateException("Mesh build failed at "+s.x+","+s.y+","+s.z, result.error);
                if (result.mesh != null) {
                    // Keep the live slice, sort order, first-draw time and table rows.
                    account(result,System.nanoTime());
                    s.finishBuild();
                    s.border = result.next;
                    accepted = true;
                    visible.dirtyChanged(s);
                    if (s.borderChanges != 0) invalidate(s,false);
                }
            }
        } catch (RuntimeException | Error error) {
            failure = error;
        }
        rethrow(settle(result,null,accepted,false,failure));
    }

    /** Release each ownership independently. A failed retire may already have
     * transferred the range; never submit the same range for retirement twice. */
    private Throwable settle(Result result, TerrainArena.Slice slice, boolean accepted, boolean flushed,
                             Throwable failure) {
        if (!accepted) {
            counters.discarded++;
            Section s = result.section;
            if (s.inFlight == result.ticket) {
                s.inFlight = 0;
                // A failed repair must start again from the live border.
                s.awaitingColumns = s.border == null ? 0 : s.border.missing;
                s.borderChanges |= s.awaitingColumns;
            }
            failure = requeue(s,failure);
            if (slice != null && slice != s.mesh) {
                try {
                    arena.retire(slice);
                } catch (RuntimeException | Error error) {
                    failure = append(failure,error);
                }
            }
        }
        try {
            long transferred = exchange.release(result.mesh);
            if (flushed) counters.handoffBytes += transferred;
        } catch (RuntimeException | Error error) {
            failure = append(failure,error);
        }
        return failure;
    }

    private void account(Result result, long uploadStart) {
        Section s = result.section;
        counters.reusedEditRows+=result.reusedRows;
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
    public boolean drained() { return !publishing && inFlight == 0 && queue.isEmpty() && waiting.isEmpty(); }

    @Override public void close() {
        closed = true;
        // Jobs returned by shutdownNow never ran. Every other job posts one
        // result, even on cancellation. A detached upload batch settles itself.
        for (Runnable task : pool.shutdownNow()) {
            Job job = (Job)task;
            if (job.section.inFlight == job.ticket) job.section.inFlight = 0;
            inFlight--;
        }
        queue.clear();
        waiting.clear();
        Throwable failure = null;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        boolean interrupted = false;
        while (!pool.isTerminated()) {
            try {
                if (!pool.awaitTermination(deadline-System.nanoTime(),TimeUnit.NANOSECONDS)) {
                    failure = append(failure,new IllegalStateException("Timed out retiring mesh workers"));
                    break;
                }
            } catch (InterruptedException e) {
                interrupted = true;
                failure = append(failure,new IllegalStateException("Interrupted releasing mesh workers",e));
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        failure = discardCompleted(results,failure);
        rethrow(discardCompleted(edits,failure));
    }

    private Throwable discardCompleted(ConcurrentLinkedQueue<Result> completed, Throwable failure) {
        for (Result result; (result=completed.poll())!=null;) {
            inFlight--;
            failure = settle(result,null,false,false,failure);
        }
        return failure;
    }
}

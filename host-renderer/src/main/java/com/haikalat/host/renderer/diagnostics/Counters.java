package com.haikalat.host.renderer.diagnostics;

/** Cumulative diagnostics are kept out of the vertex and block loops. */
public final class Counters {
    public final FrameTrace trace;
    public final StreamStats stream = new StreamStats();

    public Counters() { this(0); }
    public Counters(int traceFrames) { trace = new FrameTrace(traceFrames); }

    public long worldPlans, indirectPasses, indirectUpdates;
    public long resumedTraversals, retainedRows, expandedRows;
    public long terrainQuads, packedQuads, packedExtraBytes, pageMigrations;
    public long submitted, callbacks, handoffs, externalDraws, discarded, uploads, bytes, frames, sameFrameMeshes;
    public final Timings queued = new Timings(), build = new Timings(), uploadBatch = new Timings();
    public final Timings firstVisible = new Timings(), capture = new Timings(), publishWait = new Timings();
    public final Timings admission = new Timings(), dependencies = new Timings(), executor = new Timings();
    public final Timings lightWait = new Timings(), neighborWait = new Timings();
    public final Timings provisionalBuild = new Timings(), borderPatch = new Timings();
    public long borderVertexBytes;
    private long initialBorderBytes, initialVertexBytes, initialIndexBytes;
    public long frameStart;
    public final Timings awaitHostFrame = new Timings(), beforeScheduler = new Timings(), schedulerWait = new Timings();
    public final Timings lastNeighborCheck = new Timings(), notificationLag = new Timings();
    public final Timings blockedThrough = new Timings(), retryWindow = new Timings();
    public final Timings afterCaptureStart = new Timings();
    private record Metric(String name, Timings data) {}
    private final Metric[] phases = {
            new Metric("queue", queued), new Metric("admission", admission), new Metric("dependencies", dependencies),
            new Metric("awaitHostFrame", awaitHostFrame), new Metric("beforeScheduler", beforeScheduler),
            new Metric("schedulerWait", schedulerWait),
            new Metric("lastNeighborCheck", lastNeighborCheck), new Metric("notificationLag", notificationLag),
            new Metric("blockedThrough", blockedThrough), new Metric("retryWindow", retryWindow),
            new Metric("lightWait", lightWait), new Metric("neighborWait", neighborWait), new Metric("capture", capture),
            new Metric("executor", executor), new Metric("build", build), new Metric("publishWait", publishWait),
            new Metric("uploadBatch", uploadBatch), new Metric("firstVisible", firstVisible),
            new Metric("afterCaptureStart", afterCaptureStart),
            new Metric("provisionalBuild", provisionalBuild), new Metric("borderPatch", borderPatch)
    };
    private final java.util.ArrayList<Timings.Cursor[]> boundaries = new java.util.ArrayList<>();
    public long indexUpdates, emptySections, emptyBatches, nativeBatches, retainedBatches;
    public long lightRegions, lightRows, extraAdmissions, earlyAir, earlyConnectivity;
    public long vertexUploads, indexUploads, vertexWrites, indexWrites, fenceIssued, fenceComplete;
    public long reusedEditRows, interiorCaptures, partialCaptures, skippedCaptureParts;
    public long mixedEditReuses, mixedEditSavedBytes;
    public long editPatches, editUnchanged, editSavedBytes;
    public long transferCopies, transferBytes, transferPeak, transferFallbackBytes, transferBusy;
    public long transferIssued, transferComplete;
    public long visibleUpdates, traversals, indexedDraws, drawGroups, reused, translated;
    public long cullDispatches, cullReuses;
    public long tableRebuilds, tablePatches, patchedRows, tableBytes, tableRemaps, retainedTableRows, splitTableTransfers;
    public long particleInstances, particleBytes, particleGroups;
    public long weatherInstances, weatherBytes, weatherGroups;
    public long faceDispatches, faceReuses, faceFallbacks;
    public long facePatchUpdates, faceRemapUpdates, faceRows, faceSkippedRows;
    public long handoffBytes;
    public long atlasUploads, atlasInstances, unlitInstances;
    public long modelUploads, modelInstances, modelVertices, modelGroups, modelBytes, modelFallbacks;
    public long occludedBodies;
    public long skippedBodyPoses;
    public int renderedEntities, culledEntities;

    public void begin() {
        frameStart = System.nanoTime();
        trace.begin(++frames);
        renderedEntities = culledEntities = 0;
    }

    public void markSectionTimings() {
        initialBorderBytes = borderVertexBytes;
        initialVertexBytes = vertexUploads;
        initialIndexBytes = indexUploads;
        boundaries.clear();
        for (var phase : phases) phase.data.mark();
        stampSections();
    }

    /** O(number of metrics), without copying or sorting the samples during a measured leg. */
    public void stampSections() {
        var cursor = new Timings.Cursor[phases.length];
        for (int i=0;i<phases.length;i++) cursor[i]=phases[i].data.cursor();
        boundaries.add(cursor);
    }

    public String sectionTimings() {
        var report=new StringBuilder();
        for (var phase : phases) report.append(phase.data.sinceMark(phase.name));
        for (int leg=1;leg<boundaries.size();leg++) {
            var start=boundaries.get(leg-1);
            var end=boundaries.get(leg);
            for (int i=0;i<phases.length;i++) {
                var phase=phases[i];
                report.append(phase.data.between("leg"+leg+"."+phase.name,start[i],end[i]));
            }
        }
        return report.append(" borderVertexBytes=").append(borderVertexBytes-initialBorderBytes)
                .append(" vertexBytes=").append(vertexUploads-initialVertexBytes)
                .append(" indexBytes=").append(indexUploads-initialIndexBytes).toString();
    }

    public String summary() {
        return "frames=" + frames + " submits=" + submitted + " events=" + callbacks + " handoffs=" + handoffs
                + " externalDraws=" + externalDraws + " translated=" + translated + " uploads=" + uploads + " sameFrameMeshes=" + sameFrameMeshes
                + " unlitInstances=" + unlitInstances + " lightRegions=" + lightRegions + " lightRows=" + lightRows
                + " extraAdmissions=" + extraAdmissions + " earlyAir=" + earlyAir + " earlyConnectivity=" + earlyConnectivity
                + " bytes=" + bytes + " handoffBytes=" + handoffBytes + " discarded=" + discarded + " traversals=" + traversals
                + " resumedTraversals=" + resumedTraversals + " retainedRows=" + retainedRows
                + " expandedRows=" + expandedRows + " visibilityUpdates=" + visibleUpdates + " draws=" + indexedDraws + " groups=" + drawGroups
                + " worldPlans=" + worldPlans + " indirectPasses=" + indirectPasses
                + " indirectUpdates=" + indirectUpdates
                + " cullDispatches=" + cullDispatches + " cullReuses=" + cullReuses
                + " terrainQuads=" + terrainQuads + " packedQuads=" + packedQuads
                + " packedExtraBytes=" + packedExtraBytes + " pageMigrations=" + pageMigrations
                + " vertexUploadBytes=" + vertexUploads + " indexUploadBytes=" + indexUploads
                + " vertexWrites=" + vertexWrites + " indexWrites=" + indexWrites
                + " transferCopies=" + transferCopies + " transferBytes=" + transferBytes + " transferPeak=" + transferPeak
                + " transferFallbackBytes=" + transferFallbackBytes + " transferBusy=" + transferBusy
                + " transferIssued=" + transferIssued + " transferComplete=" + transferComplete
                + " tableRebuilds=" + tableRebuilds + " tablePatches=" + tablePatches
                + " patchedRows=" + patchedRows + " tableBytes=" + tableBytes
                + " tableRemaps=" + tableRemaps + " retainedTableRows=" + retainedTableRows + " splitTableTransfers=" + splitTableTransfers
                + " particleInstances=" + particleInstances + " particleBytes=" + particleBytes + " particleGroups=" + particleGroups
                + " facePatchUpdates=" + facePatchUpdates + " faceRemapUpdates=" + faceRemapUpdates + " faceRows=" + faceRows + " faceSkippedRows=" + faceSkippedRows
                + " faceDispatches=" + faceDispatches + " faceReuses=" + faceReuses + " faceFallbacks=" + faceFallbacks
                + " modelUploads=" + modelUploads + " modelInstances=" + modelInstances + " modelVertices=" + modelVertices
                + " weatherInstances=" + weatherInstances + " weatherBytes=" + weatherBytes + " weatherGroups=" + weatherGroups
                + " atlasUploads=" + atlasUploads + " atlasInstances=" + atlasInstances
                + " modelGroups=" + modelGroups + " modelBytes=" + modelBytes + " modelFallbacks=" + modelFallbacks
                + " occludedBodies=" + occludedBodies
                + " skippedBodyPoses=" + skippedBodyPoses
                + " reusedEditRows=" + reusedEditRows
                + " interiorCaptures=" + interiorCaptures
                + " partialCaptures=" + partialCaptures + " skippedCaptureParts=" + skippedCaptureParts
                + " mixedEditReuses=" + mixedEditReuses + " mixedEditSavedBytes=" + mixedEditSavedBytes
                + " editPatches=" + editPatches + " editUnchanged=" + editUnchanged + " editSavedBytes=" + editSavedBytes
                + " reused=" + reused + " indexUpdates=" + indexUpdates + " empty=" + emptySections + stream.report()
                + " emptyBatches=" + emptyBatches + " nativeBatches=" + nativeBatches + " retainedBatches=" + retainedBatches
                + queued.report("queue") + admission.report("admission") + dependencies.report("dependencies")
                + awaitHostFrame.report("awaitHostFrame") + beforeScheduler.report("beforeScheduler") + schedulerWait.report("schedulerWait")
                + lastNeighborCheck.report("lastNeighborCheck") + notificationLag.report("notificationLag")
                + blockedThrough.report("blockedThrough") + retryWindow.report("retryWindow")
                + lightWait.report("lightWait") + neighborWait.report("neighborWait")
                + capture.report("capture") + executor.report("executor") + build.report("build")
                + publishWait.report("publishWait") + uploadBatch.report("uploadBatch") + firstVisible.report("firstVisible");
    }
}

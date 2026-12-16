package com.haikalat.host.renderer.terrain;

import com.haikalat.host.frontend.blaze3d.TerrainBufferAccess;
import com.haikalat.host.frontend.scene.SectionAccess;
import com.haikalat.host.resource.BorrowedTarget;
import com.haikalat.host.resource.ProgramGeneration;
import com.haikalat.host.renderer.terrain.SolidFrustumCulling.Dispatch;
import com.haikalat.host.runtime.NativeView;
import com.kaleblangley.haikalat.backend.GlCapabilityContract;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.backend.state.HostGlState;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.device.GlRenderDevice;
import com.kaleblangley.haikalat.render3d.geometry.GpuIndexedDrawCuller;
import com.kaleblangley.haikalat.rendering.geometry.IndexedDraw;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.NoSuchElementException;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static org.lwjgl.opengl.GL45C.*;

/** Runs inside stock terrain iterators, between the layer's ShaderInstance.apply() and clear(). */
public final class NativeTerrainRenderer implements AutoCloseable {
    private static final Logger LOG = LogUtils.getLogger();
    private static final int RUN_LIMIT = 4096;
    // At high view distances most rows do not contribute a draw to the current layer.
    private static final int VISIBLE_LIMIT = 4 * RUN_LIMIT;
    private static final Class<?> STOCK_ITERATOR = new ObjectArrayList<>().listIterator(0).getClass();

    private final NativeView frames;
    private final boolean direct, useCuller, ordered, storageDiagnostics, earlyFlush, nvidiaSyncDebug;
    private final ArenaLayout layout;
    private final boolean directUpload;
    private final FaceView faceView;
    private long skippedQuads;
    private final LayerState[] layers = new LayerState[TerrainLayer.values().length];
    private TerrainArena arena;
    private GlBuffer index;
    private ByteBuffer commands, offsetData;
    private SolidDrawBatch draws;
    private SolidFrustumCulling culling;
    private GlRenderDevice device;
    private GlCapabilityContract.ContextIdentity dispatch;
    private long budgetFrame = -1;
    private boolean disabled, ownsDebugSync;
    private VisibleLayers<RenderSection, CompiledSection> visible;
    private long skippedTripwire;
    private long nativeDraws, vanillaDraws, submissions, cullSubmissions, uploadBytes, blockSplits;
    private long reusedRuns, reusedDraws, encodedBytes;
    private long rebasedDraws, earlyFlushes, lastFlushFrame = -1;
    private long selectionNs, recordNs, projectionNs, tripwireNs;
    private long nextStorageReport;

    public NativeTerrainRenderer(NativeView frames, TerrainMode mode, boolean storageDiagnostics, boolean earlyFlush,
                                 boolean nvidiaSyncDebug, boolean terrainFaces, ArenaLayout layout, boolean directUpload) {
        this.frames = frames;
        direct = mode == TerrainMode.SOLID_DIRECT;
        useCuller = mode.cull();
        ordered = mode.translucent();
        this.storageDiagnostics = storageDiagnostics;
        this.earlyFlush = earlyFlush && mode.cutouts();
        this.nvidiaSyncDebug = nvidiaSyncDebug;
        this.faceView = terrainFaces && mode == TerrainMode.ORDERED ? new FaceView() : null;
        this.layout = layout;
        this.directUpload = directUpload;
        for (var layer : TerrainLayer.values()) {
            if (TerrainLayer.select(layer.type(), mode) != null) layers[layer.ordinal()] = new LayerState(layer);
        }
    }

    public ObjectListIterator<RenderSection> wrap(Minecraft game, TerrainLayer layer,
                                                   ObjectListIterator<RenderSection> original,
                                                   double x, double y, double z) {
        LayerState state = layers[layer.ordinal()];
        return state == null || disabled || !frames.canOwnStage() || original.getClass() != STOCK_ITERATOR
                ? original : new Cursor(game, state, original, x, y, z);
    }

    /** Called after the real Tripwire shader applies. Only consume a proven empty stock loop.
     * A changed list, mesh or range falls through at its original position, even on a late mismatch. */
    public void skipEmptyTripwire(ObjectListIterator<RenderSection> sections) {
        if (disabled || visible == null || visible.size() == 0 || !visible.empty(VisibleLayers.TRIPWIRE) || !frames.canOwnStage()
                || sections.getClass() != STOCK_ITERATOR || sections.nextIndex() != 0) return;
        try {
            long before = storageDiagnostics ? System.nanoTime() : 0;
            boolean captured = visible.capture(sections, false);
            if (storageDiagnostics) tripwireNs += System.nanoTime() - before;
            if (!captured) return;
            if (visible.empty(VisibleLayers.TRIPWIRE)) skippedTripwire++;
            else ResidentRun.rewind(sections, 0);
        } catch (RuntimeException failure) {
            failedBeforeIssue(failure);
        }
    }

    private static CompiledSection stockMesh(RenderSection section) {
        return section != null && section.getClass() == RenderSection.class && section instanceof SectionAccess
                ? section.getCompiled() : null;
    }

    private static int layerMask(RenderSection section, CompiledSection mesh) {
        if (mesh == CompiledSection.EMPTY || mesh == CompiledSection.UNCOMPILED) return 0;
        return mesh.getClass() == CompiledSection.class ? ((SectionAccess) section).haikalatHost$layerMask(mesh) : -1;
    }

    public boolean tryDirectUpload(TerrainGeometry geometry, ByteBuffer bytes, TerrainGeometry.VertexBinding binding) {
        if (!directUpload || disabled || arena == null || !dispatch.matchesCurrentDispatch()) return false;
        LayerState layer = layers[geometry.layer().ordinal()];
        if (layer == null || layer.type.sorted() || layer.shader == null || layer.reload != frames.frameReloadGeneration()
                || layer.pipeline != frames.framePipelineGeneration() || layer.original != layer.type.shader()
                || !ProgramGeneration.originalLink(layer.original)) {
            return false;
        }
        return arena.upload(geometry, bytes, binding);
    }

    private boolean prepare(Minecraft game, LayerState layer) {
        if (!frames.canOwnStage() || (dispatch != null && !dispatch.matchesCurrentDispatch())) return false;
        BorrowedTarget target = layer.target(game, frames);
        if (target == null || !target.isCurrent()) return false;
        ShaderInstance original = RenderSystem.getShader();
        if (original == null || original != layer.type.shader() || !ProgramGeneration.originalLink(original)) return false;
        if (device == null) {
            var capabilities = GlCapabilityContract.inspectCurrent();
            if (!capabilities.meetsRequirements()) {
                disabled = true;
                LOG.info("Haikalat terrain left external. {}", capabilities.summary());
                return false;
            }
            if (dispatch == null) dispatch = GlCapabilityContract.captureCurrentDispatch();
        }
        if (glGetInteger(GL_CURRENT_PROGRAM) != original.getId()
                || glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) != target.framebuffer()
                || glGetBoolean(GL_TRANSFORM_FEEDBACK_ACTIVE)) return false;
        long reload = frames.frameReloadGeneration();
        if (!layer.prepareShader(game, original, reload, frames.framePipelineGeneration(), direct)) return false;
        if (device == null) {
            try {
                initialize();
            } catch (RuntimeException | Error failure) {
                try {
                    releaseGpu();
                } catch (RuntimeException | Error cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
        long frame = frames.frameId();
        if (budgetFrame != frame) {
            arena.beginFrame(budgetFrame);
            budgetFrame = frame;
            if (storageDiagnostics) reportStorage();
        }
        return true;
    }

    private void initialize() {
        if (DefaultVertexFormat.BLOCK.getVertexSize() != TerrainGeometry.STRIDE) {
            throw new IllegalStateException("Unsupported Minecraft block stride");
        }
        arena = new TerrainArena(layout, ordered, faceView != null, storageDiagnostics, directUpload);
        if (faceView == null) {
            index = GlBuffer.staticIndexBuffer();
            var indexData = MemoryUtil.memAllocInt(TerrainGeometry.MAX_VERTICES / 4 * 6);
            try {
                for (int base = 0; base < TerrainGeometry.MAX_VERTICES; base += 4) {
                    indexData.put(base).put(base + 1).put(base + 2).put(base + 2).put(base + 3).put(base);
                }
                indexData.flip();
                index.upload(indexData);
            } finally {
                MemoryUtil.memFree(indexData);
            }
        }
        if (!direct) {
            if (ordered) visible = new VisibleLayers<>(VISIBLE_LIMIT,
                    NativeTerrainRenderer::stockMesh, NativeTerrainRenderer::layerMask);
            for (LayerState layer : layers) {
                if (layer == null) continue;
                layer.indirect = new GlBuffer(GL_DRAW_INDIRECT_BUFFER, GL_STREAM_DRAW);
                layer.offsets = new GlBuffer(GL_ARRAY_BUFFER, GL_STREAM_DRAW);
                layer.resident = ordered ? ResidentRun.projected(RUN_LIMIT) : new ResidentRun<>(RUN_LIMIT);
            }
            commands = MemoryUtil.memAlloc(RUN_LIMIT * SolidDrawBatch.COMMAND_BYTES);
            offsetData = MemoryUtil.memAlloc(RUN_LIMIT * SolidDrawBatch.OFFSET_BYTES);
            if (useCuller) {
                try {
                    culling = new SolidFrustumCulling(RUN_LIMIT);
                    for (LayerState layer : layers) {
                        if (layer != null && !layer.type.sorted()) layer.cullState = new SolidFrustumCulling.Layer();
                    }
                } catch (RuntimeException unavailable) {
                    LOG.warn("Haikalat solid GPU frustum culling unavailable. Continuing with MDI.", unavailable);
                }
            }
        }
        draws = new SolidDrawBatch(RUN_LIMIT, commands, offsetData, direct);
        for (LayerState layer : layers) {
            if (layer == null) continue;
            layer.arrays = new int[layout.maxBlocks()];
            if (layer.arrays.length > 1) layer.runs = new BlockRuns(RUN_LIMIT);
            array(layer, 0);
        }
        device = new GlRenderDevice();
        // Explicit per-context opt-in. Minecraft enables GL_DEBUG_OUTPUT even in a normal
        // context. Only change callback timing, leaving the output switch and callback alone.
        if (nvidiaSyncDebug && "NVIDIA Corporation".equals(glGetString(GL_VENDOR))
                && (glGetInteger(GL_CONTEXT_FLAGS) & GL_CONTEXT_FLAG_DEBUG_BIT) == 0
                && !glIsEnabled(GL_DEBUG_OUTPUT_SYNCHRONOUS)) {
            glEnable(GL_DEBUG_OUTPUT_SYNCHRONOUS);
            ownsDebugSync = true;
            LOG.info("Haikalat NVIDIA synchronous debug flag enabled for this terrain context");
        }
        LOG.info("Haikalat 0.29.2 terrain ready with a {} MiB vertex arena ({}), max={} MiB, budgetLayers={}",
                layout.initialBytes() >> 20, mode(), layout.maximumBytes() >> 20, layout.budgetLayers());
    }

    private int array(LayerState layer, int block) {
        int vao = layer.arrays[block];
        if (vao == 0) {
            vao = layer.arrays[block] = glCreateVertexArrays();
            configureArray(vao, arena.bufferId(block), layer.type.sorted() || faceView != null
                    ? arena.indexBufferId() : index.id(), layer.offsets);
        }
        return vao;
    }

    private void configureArray(int vao, int vertices, int elementBuffer, GlBuffer offsets) {
        if (vao == 0) throw new IllegalStateException("Cannot allocate terrain VAO");
        glVertexArrayVertexBuffer(vao, 0, vertices, 0, TerrainGeometry.STRIDE);
        glVertexArrayElementBuffer(vao, elementBuffer);
        var format = DefaultVertexFormat.BLOCK;
        glVertexArrayAttribFormat(vao, 0, 3, GL_FLOAT, false, format.getOffset(VertexFormatElement.POSITION));
        glVertexArrayAttribFormat(vao, 1, 4, GL_UNSIGNED_BYTE, true, format.getOffset(VertexFormatElement.COLOR));
        glVertexArrayAttribFormat(vao, 2, 2, GL_FLOAT, false, format.getOffset(VertexFormatElement.UV0));
        glVertexArrayAttribIFormat(vao, 3, 2, GL_SHORT, format.getOffset(VertexFormatElement.UV2));
        for (int i = 0; i < 4; i++) {
            glEnableVertexArrayAttrib(vao, i);
            glVertexArrayAttribBinding(vao, i, 0);
        }
        if (offsets != null) {
            // The offset stream and divisor live in this private VAO. Stock VAOs and SSBO slots stay untouched.
            int attribute = TerrainShader.OFFSET_ATTRIBUTE;
            glVertexArrayVertexBuffer(vao, 1, offsets.id(), 0L, SolidDrawBatch.OFFSET_BYTES);
            glVertexArrayAttribFormat(vao, attribute, 3, GL_FLOAT, false, 0);
            glVertexArrayAttribBinding(vao, attribute, 1);
            glVertexArrayBindingDivisor(vao, 1, 1);
            glEnableVertexArrayAttrib(vao, attribute);
        }
    }

    private static final class LayerState {
        final TerrainLayer type;
        final Predicate<CompiledSection> stillEmpty;
        final TerrainRanges.Visibility visibility = new TerrainRanges.Visibility();
        long reload = -1, pipeline = -1, nativeDraws, vanillaDraws, submissions, visibleVersion;
        boolean filtered;
        long skippedQuads;
        ShaderInstance original;
        TerrainShader shader;
        BorrowedTarget target;
        GlBuffer indirect, offsets;
        int[] arrays;
        BlockRuns runs;
        long blockSplits;
        ResidentRun<VertexBuffer> resident;
        SolidFrustumCulling.Layer cullState;

        LayerState(TerrainLayer type) {
            this.type = type;
            stillEmpty = mesh -> mesh == CompiledSection.EMPTY || mesh == CompiledSection.UNCOMPILED
                    || mesh != null && mesh.getClass() == CompiledSection.class && mesh.isEmpty(type.type());
        }

        BorrowedTarget target(Minecraft game, NativeView frames) {
            if (!type.sorted() || !Minecraft.useShaderTransparency()) {
                var main = frames.mainTarget();
                return target = main != null && main.identity() == game.getMainRenderTarget() ? main : null;
            }
            var current = game.levelRenderer.getTranslucentTarget();
            if (current == null) return target = null;
            if (target == null || target.identity() != current || !target.isCurrent()) target = BorrowedTarget.tryCapture(current);
            return target;
        }

        boolean prepareShader(Minecraft game, ShaderInstance current, long generation, long configuration, boolean direct) {
            if (reload == generation && pipeline == configuration && original == current) return shader != null;
            if (resident != null) resident.reset();
            TerrainShader candidate = null;
            try {
                candidate = TerrainShader.create(game.getResourceManager(), type, current, direct);
            } catch (IOException | RuntimeException rejected) {
                LOG.info("Haikalat terrain layer {} left external for resource generation {}. {}",
                        type.resourceName(), generation, rejected.getMessage());
            }
            var previous = shader;
            shader = candidate;
            reload = generation;
            pipeline = configuration;
            original = current;
            if (previous != null) previous.close();
            return shader != null;
        }
    }

    private enum Update { FULL, OFFSETS, REPLAY }

    private Dispatch record(LayerState layer, int count, VertexBuffer lastVbo, float x, float y, float z, Update update) {
        TerrainShader current = layer.shader;
        ShaderInstance original = current.original();
        if (direct) {
            int chunkOffset = original.CHUNK_OFFSET.getLocation();
            frames.recordNative(device,
                    () -> restoreVanilla(original, lastVbo, x, y, z),
                    buffer -> {
                        buffer.useProgram(original.getId());
                        if (layer.runs == null) {
                            buffer.bindVertexArray(layer.arrays[0]).custom(() -> drawDirect(0, count, original.getId(), chunkOffset));
                        } else {
                            for (int i = 0; i < layer.runs.size(); i++) {
                                int start = layer.runs.start(i), end = layer.runs.end(i);
                                buffer.bindVertexArray(array(layer, layer.runs.block(i)))
                                        .custom(() -> drawDirect(start, end, original.getId(), chunkOffset));
                            }
                        }
                    });
            return Dispatch.NONE;
        }
        GlBuffer indirect = layer.indirect, offsets = layer.offsets;
        if (update == Update.FULL) {
            indirect.upload(draws.commandsForUpload());
            encodedBytes += (long) count * SolidDrawBatch.COMMAND_BYTES;
        }
        if (update != Update.REPLAY) {
            offsets.upload(draws.offsetsForUpload());
            encodedBytes += (long) count * SolidDrawBatch.OFFSET_BYTES;
        }
        SolidFrustumCulling frustum = layer.cullState == null ? null : culling;
        current.copyUniforms(frustum);
        Dispatch dispatch = frustum == null ? Dispatch.NONE : frustum.prepare(layer.cullState, update == Update.REPLAY);
        if (dispatch != Dispatch.NONE) {
            var batch = new GpuIndexedDrawCuller.Draws(indirect, 0L, count, 0);
            var boundary = HostGlState.captureIndirectDrawBindings(SolidFrustumCulling.FIRST_STORAGE_BINDING,
                    GpuIndexedDrawCuller.STORAGE_BINDINGS);
            frames.recordNative(device, () -> {
                boundary.close();
                restoreVanilla(original, lastVbo, x, y, z);
            }, buffer -> {
                frustum.record(buffer, layer.cullState, dispatch, batch);
                buffer.useProgram(current.program());
                if (layer.runs == null) {
                    buffer.bindVertexArray(layer.arrays[0]);
                    batch.recordDraw(buffer, IndexedDraw.Topology.TRIANGLES, IndexedDraw.IndexType.UINT32);
                } else {
                    recordBatch(buffer, layer, GL_UNSIGNED_INT, count);
                }
            });
            return dispatch;
        }
        int previousIndirect = glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING);
        Runnable restore = () -> {
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER, previousIndirect);
            restoreVanilla(original, lastVbo, x, y, z);
        };
        boolean sorted = layer.type.sorted();
        int indexType = sorted || faceView != null ? GL_UNSIGNED_SHORT : GL_UNSIGNED_INT;
        Consumer<CommandBuffer> recorder = buffer -> recordBatch(buffer.useProgram(current.program()), layer, indexType, count);
        if (sorted) frames.recordTranslated(device, restore, recorder);
        else frames.recordNative(device, restore, recorder);
        return Dispatch.NONE;
    }

    private void recordBatch(CommandBuffer commands, LayerState layer, int indexType, int count) {
        BlockRuns runs = layer.runs;
        if (runs == null) {
            commands.bindVertexArray(layer.arrays[0]).multiDrawElementsIndirect(GL_TRIANGLES, indexType, layer.indirect, 0L, count, 0);
            return;
        }
        for (int i = 0; i < runs.size(); i++) {
            commands.bindVertexArray(array(layer, runs.block(i)))
                    .multiDrawElementsIndirect(GL_TRIANGLES, indexType, layer.indirect, runs.offset(i), runs.count(i), 0);
        }
    }

    private void reportStorage() {
        long now = System.nanoTime();
        if (nextStorageReport != 0 && now - nextStorageReport < 0) return;
        nextStorageReport = now + 1_000_000_000L;
        var stats = arena.snapshot();
        var sorted = arena.indexSnapshot();
        var timings = frames.boundaries();
        long indexBytes = faceView == null ? (long) TerrainGeometry.MAX_VERTICES / 4 * 6 * Integer.BYTES
                : (long) QuadFaces.SEQUENTIAL_INDICES * Short.BYTES;
        long dynamicBytes = sorted != null ? (long) sorted.capacity() * Short.BYTES : 0;
        long liveBytes = sorted != null ? sorted.allocatedUnits() * Short.BYTES : 0;
        System.out.println("TERRAIN_STORAGE " + System.currentTimeMillis()
                + " vStorage=" + (long) stats.capacity() * TerrainGeometry.STRIDE
                + " vLive=" + stats.allocatedUnits() * TerrainGeometry.STRIDE
                + " vLargestFree=" + (long) stats.largestFreeRange() * TerrainGeometry.STRIDE
                + " vRanges=" + stats.activeAllocationCount()
                + " iStorage=" + (indexBytes + dynamicBytes) + " iLive=" + (indexBytes + liveBytes)
                + " iLargestFree=" + (sorted == null ? 0 : (long) sorted.largestFreeRange() * Short.BYTES)
                + " iRanges=" + (sorted == null ? 0 : sorted.activeAllocationCount())
                + " retiringBatches=" + arena.pendingBatches()
                + " fenceIssued=" + arena.submittedThrough() + " fenceComplete=" + arena.completedThrough()
                + " indexUploadBytes=" + arena.indexBytes()
                + " budgetMisses=" + arena.budgetMisses() + " capacityMisses=" + arena.capacityMisses()
                + " failedSearches=" + arena.failedSearches() + " evictions=" + arena.evictions()
                + " selectionNs=" + selectionNs + " recordNs=" + recordNs + " playbackNs=" + timings.playbackNs()
                + " projectionNs=" + projectionNs + " tripwireNs=" + tripwireNs + arena.transferCounters()
                + " handoffNs=" + timings.handoffNs() + " callbacks=" + timings.callbacks()
                + " forcedSubmits=" + timings.forcedSubmits() + " handoffs=" + timings.submissions()
                + " uploadBytes=" + uploadBytes + " encodedBytes=" + encodedBytes
                + " reusedRuns=" + reusedRuns + " reusedDraws=" + reusedDraws + " nativeDraws=" + nativeDraws
                + " rebasedDraws=" + rebasedDraws + " earlyFlushes=" + earlyFlushes + " emptyTripwire=" + skippedTripwire
                + " vanillaDraws=" + vanillaDraws + " submissions=" + submissions + " cullSubmissions=" + cullSubmissions
                + " blockSplits=" + blockSplits);
    }

    private void drawDirect(int start, int end, int program, int chunkOffset) {
        for (int i = start; i < end; i++) {
            glProgramUniform3f(program, chunkOffset, draws.x(i), draws.y(i), draws.z(i));
            glDrawElementsBaseVertex(GL_TRIANGLES, draws.indexCount(i), GL_UNSIGNED_INT, 0L, draws.baseVertex(i));
        }
    }

    private static void restoreVanilla(ShaderInstance original, VertexBuffer lastVbo, float x, float y, float z) {
        // Match ShaderInstance.lastProgramId and the final section state of the original loop.
        glUseProgram(original.getId());
        original.CHUNK_OFFSET.set(x, y, z);
        original.CHUNK_OFFSET.upload();
        lastVbo.bind();
    }

    private void failedBeforeIssue(RuntimeException failure) {
        disabled = true;
        restoreDebugSync();
        LOG.warn("Haikalat terrain disabled after a preparation failure", failure);
    }

    private void restoreDebugSync() {
        if (!ownsDebugSync) return;
        if (dispatch.matchesCurrentDispatch()) {
            glDisable(GL_DEBUG_OUTPUT_SYNCHRONOUS);
            LOG.info("Haikalat NVIDIA synchronous debug flag restored");
        }
        ownsDebugSync = false;
    }

    @Override
    public void close() {
        String mode = mode();
        releaseGpu();
        if (faceView != null) LOG.info("Haikalat ordered face filtering: skipped_quads={}", skippedQuads);
        LOG.info("Haikalat terrain totals: native_draws={} vanilla_draws={} submissions={} mirror_bytes={} mode={} native_gl_draw_calls={} cull_submissions={} reused_runs={} reused_draws={} encoded_bytes={} rebased_draws={} early_flushes={} empty_tripwire={} offset_stride={}",
                nativeDraws, vanillaDraws, submissions, uploadBytes, mode, direct ? nativeDraws : submissions + blockSplits, cullSubmissions,
                reusedRuns, reusedDraws, encodedBytes, rebasedDraws, earlyFlushes, skippedTripwire, SolidDrawBatch.OFFSET_BYTES);
        for (LayerState layer : layers) {
            if (layer == null) continue;
            LOG.info("Haikalat terrain layer: layer={} native_draws={} vanilla_draws={} submissions={} block_splits={}",
                    layer.type.resourceName(), layer.nativeDraws, layer.vanillaDraws, layer.submissions, layer.blockSplits);
            if (layer.shader != null) {
                layer.shader.close();
                layer.shader = null;
            }
        }
    }

    private void releaseGpu() {
        visible = null;
        restoreDebugSync();
        if (arena != null) {
            long start = storageDiagnostics ? System.nanoTime() : 0;
            arena.close();
            if (storageDiagnostics) {
                LOG.info("Haikalat terrain transfers:{}", arena.transferCounters());
                LOG.info("Haikalat terrain drained: fence_issued={} fence_complete={} teardown_ns={} index_bytes={} budget_misses={} capacity_misses={} failed_searches={} evictions={}",
                        arena.submittedThrough(), arena.completedThrough(), System.nanoTime() - start,
                        arena.indexBytes(), arena.budgetMisses(), arena.capacityMisses(), arena.failedSearches(), arena.evictions());
            }
            arena = null;
        }
        if (culling != null) { culling.close(); culling = null; }
        for (LayerState layer : layers) {
            if (layer == null) continue;
            if (layer.arrays != null) {
                for (int vao : layer.arrays) if (vao != 0) glDeleteVertexArrays(vao);
                layer.arrays = null;
            }
            if (layer.cullState != null) { layer.cullState.close(); layer.cullState = null; }
            if (layer.offsets != null) { layer.offsets.close(); layer.offsets = null; }
            if (layer.indirect != null) { layer.indirect.close(); layer.indirect = null; }
            layer.resident = null;
        }
        if (index != null) { index.close(); index = null; }
        if (commands != null) { MemoryUtil.memFree(commands); commands = null; }
        if (offsetData != null) { MemoryUtil.memFree(offsetData); offsetData = null; }
    }

    private String mode() { return direct ? "direct" : culling == null ? "mdi" : "mdi-cull"; }

    /** Yields unsupported sections back to the original loop at their original positions. */
    private final class Cursor implements ObjectListIterator<RenderSection> {
        private final Minecraft game;
        private final LayerState layer;
        private final RenderType renderType;
        private final boolean reverse;
        private final ObjectListIterator<RenderSection> original;
        private final double cameraX, cameraY, cameraZ;
        private RenderSection next;
        private boolean started, useNative, yielded;

        Cursor(Minecraft game, LayerState layer, ObjectListIterator<RenderSection> original, double x, double y, double z) {
            this.game = game;
            this.layer = layer;
            renderType = layer.type.type();
            reverse = layer.type.sorted();
            this.original = original;
            cameraX = x;
            cameraY = y;
            cameraZ = z;
        }

        private boolean hasOriginal() { return reverse ? original.hasPrevious() : original.hasNext(); }
        private RenderSection takeOriginal() { return reverse ? original.previous() : original.next(); }

        private void rewind(int start) {
            ResidentRun.rewind(original, start);
            next = null;
        }

        private boolean matches(ResidentRun<VertexBuffer> run, boolean projected, boolean filter) {
            if (!run.geometryEligible(layer.visibility.epoch())) return false;
            if (filter != layer.filtered || filter && !run.sameCell(cameraX, cameraY, cameraZ)) return false;
            // Bounds in the compute stream are already camera-relative, unlike the MDI records.
            if (layer.cullState != null && !run.sameCamera(cameraX, cameraY, cameraZ)) return false;
            if (projected) return visible.version(layer.type.ordinal()) == layer.visibleVersion;
            return run.consumeIfCurrent(original, reverse, RenderSection::getCompiled, layer.stillEmpty);
        }

        private boolean hasSection() {
            if (next != null) return true;
            ResidentRun<VertexBuffer> candidate = null;
            try {
                if (!started) {
                    started = true;
                    useNative = prepare(game, layer);
                    if (useNative) candidate = layer.resident;
                    if (candidate != null && !hasOriginal()) candidate.reset();
                } else if (yielded && useNative) {
                    // Another VBO ran through the real loop. Revalidate before accessing mirrors again.
                    yielded = false;
                    if (!hasOriginal() || !canSubmit() || glGetBoolean(GL_TRANSFORM_FEEDBACK_ACTIVE)) useNative = false;
                }
            } catch (RuntimeException failure) {
                useNative = false;
                failedBeforeIssue(failure);
            }
            while (useNative && hasOriginal()) {
                int start = original.nextIndex();
                int count = 0;
                VertexBuffer last = null;
                float x = 0, y = 0, z = 0;
                Dispatch dispatch = Dispatch.NONE;
                Update update = Update.FULL;
                int slotIndex = layer.type.ordinal();
                boolean projected = false;
                boolean filter = false;
                long skipped = 0;
                long beforeCopies = arena.copiedBytes();
                long selectionStart = storageDiagnostics ? System.nanoTime() : 0;
                try {
                    if (faceView != null && !reverse) {
                        if (glIsEnabled(GL_PRIMITIVE_RESTART) || glIsEnabled(GL_PRIMITIVE_RESTART_FIXED_INDEX)) {
                            useNative = false;
                            return true;
                        }
                        filter = QuadFaces.ordinaryEye(cameraX, cameraY, cameraZ) && layer.shader.allowsFaceCulling(faceView);
                    }
                    if (candidate != null && visible != null) {
                        long before = storageDiagnostics ? System.nanoTime() : 0;
                        projected = visible.capture(original, reverse);
                        if (storageDiagnostics) projectionNs += System.nanoTime() - before;
                        if (!projected) {
                            // A partial or foreign list can overwrite the layer's driver buffers.
                            candidate.reset();
                            candidate = null;
                        }
                    }
                    if (candidate != null && matches(candidate, projected, filter)) {
                        skipped = layer.skippedQuads;
                        layer.visibility.visit(budgetFrame, true);
                        arena.replay(layer.type);
                        count = candidate.draws();
                        last = candidate.tail();
                        if (candidate.sameCamera(cameraX, cameraY, cameraZ)) {
                            update = Update.REPLAY;
                            x = candidate.x();
                            y = candidate.y();
                            z = candidate.z();
                        } else {
                            update = Update.OFFSETS;
                            candidate.writeOffsets(draws, cameraX, cameraY, cameraZ);
                            x = draws.x(count - 1);
                            y = draws.y(count - 1);
                            z = draws.z(count - 1);
                        }
                    } else {
                        layer.visibility.visit(budgetFrame, false);
                        if (candidate != null) candidate.reset();
                        draws.reset();
                        if (layer.runs != null) layer.runs.reset();
                        if (layer.cullState != null) culling.begin();
                        int row = start;
                        var scan = projected ? visible.scan(slotIndex, reverse) : null;
                        while (count < RUN_LIMIT) {
                            RenderSection entry;
                            CompiledSection compiled;
                            if (scan != null) {
                                int position = scan.next();
                                if (position < 0) break;
                                row = position + (reverse ? 0 : 1);
                                entry = visible.section(position);
                                compiled = visible.mesh(position);
                            } else {
                                if (!hasOriginal()) break;
                                entry = takeOriginal();
                                compiled = stockMesh(entry);
                                if (compiled == null) { next = entry; break; }
                                if (candidate != null && !candidate.append(entry, compiled)) candidate = null;
                                if (compiled == CompiledSection.EMPTY || compiled == CompiledSection.UNCOMPILED) {
                                    if (candidate != null) candidate.markEmpty();
                                    continue;
                                }
                                if (compiled.getClass() != CompiledSection.class) { next = entry; break; }
                            }
                            VertexBuffer vbo = ((SectionAccess) entry).haikalatHost$buffer(compiled, renderType, slotIndex);
                            if (vbo == null) {
                                if (projected) { next = entry; break; }
                                if (candidate != null) candidate.markEmpty();
                                continue;
                            }
                            TerrainGeometry geometry = vbo instanceof TerrainBufferAccess access ? access.haikalatHost$geometry() : null;
                            if (geometry == null || geometry.layer() != layer.type
                                    || faceView != null && geometry.vertices() > QuadFaces.MAX_VERTICES) {
                                next = entry;
                                break;
                            }
                            var slot = arena.resolve(geometry, layer.visibility);
                            if (slot == null) { next = entry; break; }
                            int firstIndex = 0, indexCount = geometry.indexCount();
                            var origin = entry.getOrigin();
                            if (reverse) {
                                var sortedIndices = arena.resolveIndices(geometry, layer.visibility);
                                if (sortedIndices == null) { next = entry; break; }
                                firstIndex = arena.firstIndex(sortedIndices);
                            } else if (filter && geometry.faces != null) {
                                int mask = QuadFaces.away(origin.getX(), origin.getY(), origin.getZ(),
                                        QuadFaces.cell(cameraX), QuadFaces.cell(cameraY), QuadFaces.cell(cameraZ));
                                mask = geometry.faces.relevant(mask);
                                if (geometry.faces.entirelyHidden(mask)) {
                                    // Preserve the command slot, offset and final VBO even when nothing survives.
                                    skipped += indexCount / 6;
                                    indexCount = 0;
                                } else if (mask != 0) {
                                    var selected = arena.resolveFaces(geometry, layer.visibility, mask);
                                    if (selected != null) {
                                        firstIndex = arena.firstIndex(selected);
                                        skipped += (indexCount - selected.units()) / 6;
                                        indexCount = selected.units();
                                    }
                                }
                            }
                            draws.appendIndexed(indexCount, firstIndex, slot.offset(),
                                    origin.getX(), origin.getY(), origin.getZ(), cameraX, cameraY, cameraZ);
                            if (layer.runs != null) layer.runs.append(slot.block());
                            if (layer.cullState != null) {
                                culling.append(geometry.bounds(), draws.x(count), draws.y(count), draws.z(count));
                            } else if (candidate != null) {
                                candidate.origin(count, origin.getX(), origin.getY(), origin.getZ());
                            }
                            count++;
                            last = vbo;
                        }
                        if (scan != null) visible.resume(original, row, next != null, count == RUN_LIMIT);
                        if (count > 0) {
                            x = draws.x(count - 1);
                            y = draws.y(count - 1);
                            z = draws.z(count - 1);
                        }
                    }
                    if (count != 0) {
                        long recordStart = storageDiagnostics ? System.nanoTime() : 0;
                        if (storageDiagnostics) selectionNs += recordStart - selectionStart;
                        if (!canSubmit()) {
                            useNative = false;
                            rewind(start);
                            return true;
                        }
                        dispatch = record(layer, count, last, x, y, z, update);
                        if (storageDiagnostics) recordNs += System.nanoTime() - recordStart;
                    }
                } catch (RuntimeException failure) {
                    failedBeforeIssue(failure);
                    useNative = false;
                    rewind(start);
                    return hasOriginal();
                } finally {
                    uploadBytes += arena.copiedBytes() - beforeCopies;
                }
                if (count > 0) {
                    // A submission failure may have issued GL commands. Its run is never replayed.
                    try {
                        frames.submit();
                        if (layer.cullState != null) culling.submitted(layer.cullState, update == Update.REPLAY, dispatch);
                        boolean complete = next == null && !hasOriginal();
                        // Start opaque GPU work while vanilla prepares entities. All Host commands
                        // were already submitted. No completion wait and no BufferSource drain.
                        if (earlyFlush && layer.type == TerrainLayer.CUTOUT && complete && lastFlushFrame != budgetFrame) {
                            glFlush();
                            lastFlushFrame = budgetFrame;
                            earlyFlushes++;
                        }
                        nativeDraws += count;
                        skippedQuads += skipped;
                        submissions++;
                        layer.nativeDraws += count;
                        layer.submissions++;
                        if (layer.runs != null) {
                            int splits = layer.runs.size() - 1;
                            blockSplits += splits;
                            layer.blockSplits += splits;
                        }
                        if (dispatch == Dispatch.CULL) cullSubmissions++;
                        if (update == Update.REPLAY) {
                            reusedRuns++;
                            reusedDraws += count;
                        } else if (candidate != null && complete) {
                            if (update == Update.OFFSETS) rebasedDraws += count;
                            candidate.publish(layer.visibility.epoch(), cameraX, cameraY, cameraZ, count, last, x, y, z);
                            if (projected) layer.visibleVersion = visible.version(slotIndex);
                            layer.filtered = filter;
                            layer.skippedQuads = skipped;
                        }
                    } catch (RuntimeException failure) {
                        disabled = true;
                        useNative = false;
                        restoreDebugSync();
                        throw failure;
                    }
                }
                // Never cache a partial layer, even if a later run ends at the end of the list.
                candidate = null;
                if (next != null) return true;
            }
            return hasOriginal();
        }

        private boolean canSubmit() {
            if (disabled || !frames.canOwnStage() || !dispatch.matchesCurrentDispatch()
                    || layer.shader == null || layer.original != RenderSystem.getShader() || layer.original != layer.type.shader()
                    || !ProgramGeneration.originalLink(layer.original)
                    || glGetInteger(GL_CURRENT_PROGRAM) != layer.original.getId()) return false;
            var target = layer.target;
            return target != null && target.isCurrent() && target == layer.target(game, frames)
                    && glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == target.framebuffer();
        }

        private RenderSection takeSection() {
            if (!hasSection()) throw new NoSuchElementException();
            RenderSection entry;
            if (next != null) {
                entry = next;
                next = null;
                yielded = true;
            } else {
                entry = takeOriginal();
            }
            // Do not invoke third-party getCompiled/isEmpty implementations an extra time for statistics.
            CompiledSection mesh = entry.getClass() == RenderSection.class ? entry.getCompiled() : null;
            if (mesh != null && mesh.getClass() == CompiledSection.class && !mesh.isEmpty(renderType)) {
                vanillaDraws++;
                layer.vanillaDraws++;
            }
            return entry;
        }

        @Override public boolean hasNext() { return !reverse && hasSection(); }
        @Override public boolean hasPrevious() { return reverse && hasSection(); }
        @Override public RenderSection next() {
            if (reverse) throw new NoSuchElementException();
            return takeSection();
        }
        @Override public RenderSection previous() {
            if (!reverse) throw new NoSuchElementException();
            return takeSection();
        }
        @Override public int nextIndex() {
            int buffered = next == null ? 0 : 1;
            return original.nextIndex() + (reverse ? buffered : -buffered);
        }
        @Override public int previousIndex() { return nextIndex() - 1; }
    }
}

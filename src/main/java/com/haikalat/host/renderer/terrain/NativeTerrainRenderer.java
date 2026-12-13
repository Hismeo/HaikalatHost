package com.haikalat.host.renderer.terrain;

import com.haikalat.host.frontend.blaze3d.TerrainBufferAccess;
import com.haikalat.host.frontend.scene.SectionAccess;
import com.haikalat.host.resource.BorrowedTarget;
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

import static org.lwjgl.opengl.GL45C.*;

/** Runs inside stock terrain iterators, between the layer's ShaderInstance.apply() and clear(). */
public final class NativeTerrainRenderer implements AutoCloseable {
    private static final Logger LOG = LogUtils.getLogger();
    private static final int RUN_LIMIT = 4096;
    private static final int SOLID_ARENA_BYTES = 96 << 20;
    private static final int OPAQUE_ARENA_BYTES = 160 << 20;

    private final NativeView frames;
    private final boolean direct, useCuller, ordered, storageDiagnostics;
    private final int arenaBytes;
    private final LayerState[] layers = new LayerState[TerrainLayer.values().length];
    private TerrainArena arena;
    private GlBuffer index;
    private ByteBuffer commands, offsetData;
    private SolidDrawBatch draws;
    private SolidFrustumCulling culling;
    private GlRenderDevice device;
    private GlCapabilityContract.ContextIdentity dispatch;
    private int vao, sortedVao;
    private long budgetFrame = -1;
    private boolean disabled;
    private long nativeDraws, vanillaDraws, submissions, cullSubmissions, uploadBytes;
    private long reusedRuns, reusedDraws, encodedBytes;
    private long selectionNs, recordNs;
    private long nextStorageReport;

    public NativeTerrainRenderer(NativeView frames, TerrainMode mode, boolean storageDiagnostics) {
        this.frames = frames;
        direct = mode == TerrainMode.SOLID_DIRECT;
        useCuller = mode.cull();
        ordered = mode.translucent();
        this.storageDiagnostics = storageDiagnostics;
        arenaBytes = mode.cutouts() ? OPAQUE_ARENA_BYTES : SOLID_ARENA_BYTES;
        for (var layer : TerrainLayer.values()) {
            if (TerrainLayer.select(layer.type(), mode) != null) layers[layer.ordinal()] = new LayerState(layer);
        }
    }

    public ObjectListIterator<RenderSection> wrap(Minecraft game, TerrainLayer layer,
                                                   ObjectListIterator<RenderSection> original,
                                                   double x, double y, double z) {
        LayerState state = layers[layer.ordinal()];
        return state == null || disabled || !frames.canOwnStage() ? original : new Cursor(game, state, original, x, y, z);
    }

    private boolean prepare(Minecraft game, LayerState layer) {
        if (!frames.canOwnStage() || (dispatch != null && !dispatch.matchesCurrentDispatch())) return false;
        BorrowedTarget target = layer.target(game, frames);
        if (target == null || !target.isCurrent()) return false;
        ShaderInstance original = RenderSystem.getShader();
        if (original == null || original != layer.type.shader()) return false;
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
        if (!layer.prepareShader(game, original, reload, direct)) return false;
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
        arena = new TerrainArena(arenaBytes, ordered);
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
        if (!direct) {
            for (LayerState layer : layers) {
                if (layer == null) continue;
                layer.indirect = new GlBuffer(GL_DRAW_INDIRECT_BUFFER, GL_STREAM_DRAW);
                layer.offsets = new GlBuffer(GL_SHADER_STORAGE_BUFFER, GL_STREAM_DRAW);
                // Compute culling writes instanceCount in place, so its input is never replayed.
                if (!useCuller) layer.resident = new ResidentRun<>(RUN_LIMIT);
            }
            commands = MemoryUtil.memAlloc(RUN_LIMIT * SolidDrawBatch.COMMAND_BYTES);
            offsetData = MemoryUtil.memAlloc(RUN_LIMIT * SolidDrawBatch.OFFSET_BYTES);
            if (useCuller) {
                try {
                    culling = new SolidFrustumCulling(RUN_LIMIT);
                } catch (RuntimeException unavailable) {
                    LOG.warn("Haikalat solid GPU frustum culling unavailable. Continuing with MDI.", unavailable);
                }
            }
        }
        draws = new SolidDrawBatch(RUN_LIMIT, commands, offsetData, direct);
        vao = glCreateVertexArrays();
        configureArray(vao, index.id());
        if (ordered) {
            sortedVao = glCreateVertexArrays();
            configureArray(sortedVao, arena.indexBufferId());
        }
        device = new GlRenderDevice();
        LOG.info("Haikalat 0.29.2 terrain ready with a {} MiB vertex arena ({})", arenaBytes >> 20, mode());
    }

    private void configureArray(int vao, int elementBuffer) {
        if (vao == 0) throw new IllegalStateException("Cannot allocate terrain VAO");
        glVertexArrayVertexBuffer(vao, 0, arena.bufferId(), 0, TerrainGeometry.STRIDE);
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
    }

    private static final class LayerState {
        final TerrainLayer type;
        final TerrainRanges.Visibility visibility = new TerrainRanges.Visibility();
        long reload = -1, nativeDraws, vanillaDraws, submissions;
        ShaderInstance original;
        TerrainShader shader;
        BorrowedTarget target;
        GlBuffer indirect, offsets;
        ResidentRun<VertexBuffer> resident;

        LayerState(TerrainLayer type) {
            this.type = type;
        }

        BorrowedTarget target(Minecraft game, NativeView frames) {
            if (!type.sorted() || !Minecraft.useShaderTransparency()) return target = frames.mainTarget();
            var current = game.levelRenderer.getTranslucentTarget();
            if (current == null) return target = null;
            if (target == null || target.identity() != current || !target.isCurrent()) target = BorrowedTarget.tryCapture(current);
            return target;
        }

        boolean prepareShader(Minecraft game, ShaderInstance current, long generation, boolean direct) {
            if (reload == generation && original == current) return shader != null;
            if (resident != null) resident.reset();
            TerrainShader candidate = null;
            try {
                candidate = TerrainShader.create(game.getResourceManager(), type, current, direct);
            } catch (IOException | RuntimeException rejected) {
                LOG.info("Haikalat terrain layer {} left external for resource generation {}. {}",
                        type.resourceName(), generation, rejected.getMessage());
            }
            if (shader != null) shader.close();
            shader = candidate;
            reload = generation;
            original = current;
            return shader != null;
        }
    }

    /** Only the bindings touched by this segment. Indexed and generic SSBO bindings are independent. */
    private record Boundary(int indirect, int storage, int indexedStorage, long start, long size) {
        static Boundary capture() {
            int indexed = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, TerrainShader.OFFSET_BINDING);
            return new Boundary(glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING), glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING),
                    indexed, indexed == 0 ? 0 : glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, TerrainShader.OFFSET_BINDING),
                    indexed == 0 ? 0 : glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, TerrainShader.OFFSET_BINDING));
        }

        void restore() {
            if (indexedStorage != 0 && size > 0) {
                glBindBufferRange(GL_SHADER_STORAGE_BUFFER, TerrainShader.OFFSET_BINDING, indexedStorage, start, size);
            } else {
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, TerrainShader.OFFSET_BINDING, indexedStorage);
            }
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, storage);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER, indirect);
        }
    }

    private boolean record(LayerState layer, int count, VertexBuffer lastVbo, float x, float y, float z, boolean reuse) {
        TerrainShader current = layer.shader;
        ShaderInstance original = current.original();
        if (direct) {
            int chunkOffset = original.CHUNK_OFFSET.getLocation();
            frames.recordNative(device,
                    () -> restoreVanilla(original, lastVbo, x, y, z),
                    buffer -> buffer.useProgram(original.getId()).bindVertexArray(vao)
                            .custom(() -> drawDirect(count, original.getId(), chunkOffset)));
            return false;
        }
        GlBuffer indirect = layer.indirect, offsets = layer.offsets;
        if (!reuse) {
            indirect.upload(draws.commandsForUpload());
            offsets.upload(draws.offsetsForUpload());
            encodedBytes += (long) count * (SolidDrawBatch.COMMAND_BYTES + SolidDrawBatch.OFFSET_BYTES);
        }
        SolidFrustumCulling frustum = culling;
        current.copyUniforms(frustum);
        if (frustum != null && frustum.prepare()) {
            var batch = new GpuIndexedDrawCuller.Draws(indirect, 0L, count, 0);
            var boundary = HostGlState.captureIndirectDrawBindings(TerrainShader.OFFSET_BINDING,
                    1 + GpuIndexedDrawCuller.STORAGE_BINDINGS);
            frames.recordNative(device, () -> {
                boundary.close();
                restoreVanilla(original, lastVbo, x, y, z);
            }, buffer -> {
                frustum.record(buffer, batch);
                buffer.useProgram(current.program()).bindVertexArray(vao)
                        .bindStorageBuffer(TerrainShader.OFFSET_BINDING, offsets, 0, (long) count * SolidDrawBatch.OFFSET_BYTES);
                batch.recordDraw(buffer, IndexedDraw.Topology.TRIANGLES, IndexedDraw.IndexType.UINT32);
            });
            return true;
        }
        Boundary boundary = Boundary.capture();
        Runnable restore = () -> {
            boundary.restore();
            restoreVanilla(original, lastVbo, x, y, z);
        };
        boolean sorted = layer.type.sorted();
        Consumer<CommandBuffer> recorder = buffer -> buffer.useProgram(current.program()).bindVertexArray(sorted ? sortedVao : vao)
                .bindStorageBuffer(TerrainShader.OFFSET_BINDING, offsets, 0, (long) count * SolidDrawBatch.OFFSET_BYTES)
                .multiDrawElementsIndirect(GL_TRIANGLES, sorted ? GL_UNSIGNED_SHORT : GL_UNSIGNED_INT, indirect, 0L, count, 0);
        if (sorted) frames.recordTranslated(device, restore, recorder);
        else frames.recordNative(device, restore, recorder);
        return false;
    }

    private void reportStorage() {
        long now = System.nanoTime();
        if (nextStorageReport != 0 && now - nextStorageReport < 0) return;
        nextStorageReport = now + 1_000_000_000L;
        var stats = arena.snapshot();
        var sorted = arena.indexSnapshot();
        var timings = frames.boundaries();
        long indexBytes = (long) TerrainGeometry.MAX_VERTICES / 4 * 6 * Integer.BYTES;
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
                + " handoffNs=" + timings.handoffNs() + " callbacks=" + timings.callbacks()
                + " forcedSubmits=" + timings.forcedSubmits() + " handoffs=" + timings.submissions()
                + " uploadBytes=" + uploadBytes + " encodedBytes=" + encodedBytes
                + " reusedRuns=" + reusedRuns + " reusedDraws=" + reusedDraws + " nativeDraws=" + nativeDraws
                + " vanillaDraws=" + vanillaDraws + " submissions=" + submissions + " cullSubmissions=" + cullSubmissions);
    }

    private void drawDirect(int count, int program, int chunkOffset) {
        for (int i = 0; i < count; i++) {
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
        LOG.warn("Haikalat terrain disabled after a preparation failure", failure);
    }

    @Override
    public void close() {
        String mode = mode();
        releaseGpu();
        LOG.info("Haikalat terrain totals: native_draws={} vanilla_draws={} submissions={} mirror_bytes={} mode={} native_gl_draw_calls={} cull_submissions={} reused_runs={} reused_draws={} encoded_bytes={}",
                nativeDraws, vanillaDraws, submissions, uploadBytes, mode, direct ? nativeDraws : submissions, cullSubmissions,
                reusedRuns, reusedDraws, encodedBytes);
        for (LayerState layer : layers) {
            if (layer == null) continue;
            LOG.info("Haikalat terrain layer: layer={} native_draws={} vanilla_draws={} submissions={}",
                    layer.type.resourceName(), layer.nativeDraws, layer.vanillaDraws, layer.submissions);
            if (layer.shader != null) {
                layer.shader.close();
                layer.shader = null;
            }
        }
    }

    private void releaseGpu() {
        if (arena != null) {
            long start = storageDiagnostics ? System.nanoTime() : 0;
            arena.close();
            if (storageDiagnostics) {
                LOG.info("Haikalat terrain drained: fence_issued={} fence_complete={} teardown_ns={} index_bytes={} budget_misses={} capacity_misses={} failed_searches={} evictions={}",
                        arena.submittedThrough(), arena.completedThrough(), System.nanoTime() - start,
                        arena.indexBytes(), arena.budgetMisses(), arena.capacityMisses(), arena.failedSearches(), arena.evictions());
            }
            arena = null;
        }
        if (culling != null) { culling.close(); culling = null; }
        if (sortedVao != 0) { glDeleteVertexArrays(sortedVao); sortedVao = 0; }
        if (vao != 0) { glDeleteVertexArrays(vao); vao = 0; }
        for (LayerState layer : layers) {
            if (layer == null) continue;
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
        private boolean started, useNative;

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

        private boolean matches(ResidentRun<VertexBuffer> run, int start) {
            if (!run.eligible(layer.visibility.epoch(), cameraX, cameraY, cameraZ)) return false;
            int i = 0;
            while (hasOriginal()) {
                RenderSection entry = takeOriginal();
                if (entry.getClass() != RenderSection.class || !run.matches(i++, entry, entry.getCompiled())) {
                    rewind(start);
                    return false;
                }
            }
            if (i == run.size()) return true;
            rewind(start);
            return false;
        }

        private boolean hasSection() {
            if (next != null) return true;
            ResidentRun<VertexBuffer> candidate = null;
            if (!started) {
                started = true;
                try {
                    useNative = prepare(game, layer);
                    if (useNative) candidate = layer.resident;
                    if (candidate != null && !hasOriginal()) candidate.reset();
                } catch (RuntimeException failure) {
                    failedBeforeIssue(failure);
                }
            }
            while (useNative && hasOriginal()) {
                int start = original.nextIndex();
                int count = 0;
                VertexBuffer last = null;
                float x = 0, y = 0, z = 0;
                boolean culled = false, reuse = false;
                long beforeCopies = arena.copiedBytes();
                long selectionStart = storageDiagnostics ? System.nanoTime() : 0;
                try {
                    if (candidate != null && matches(candidate, start)) {
                        reuse = true;
                        layer.visibility.visit(budgetFrame, true);
                        count = candidate.draws();
                        last = candidate.tail();
                        x = candidate.x();
                        y = candidate.y();
                        z = candidate.z();
                    } else {
                        layer.visibility.visit(budgetFrame, false);
                        if (candidate != null) candidate.reset();
                        draws.reset();
                        if (culling != null) culling.begin();
                        while (count < RUN_LIMIT && hasOriginal()) {
                            RenderSection entry = takeOriginal();
                            if (entry.getClass() != RenderSection.class || !(entry instanceof SectionAccess section)) {
                                next = entry;
                                break;
                            }
                            var compiled = entry.getCompiled();
                            if (candidate != null && !candidate.append(entry, compiled)) candidate = null;
                            if (compiled == CompiledSection.EMPTY || compiled == CompiledSection.UNCOMPILED) continue;
                            if (compiled.getClass() != CompiledSection.class) {
                                next = entry;
                                break;
                            }
                            VertexBuffer vbo = section.haikalatHost$buffer(compiled, renderType, layer.type.ordinal());
                            if (vbo == null) continue;
                            TerrainGeometry geometry = vbo instanceof TerrainBufferAccess access ? access.haikalatHost$geometry() : null;
                            if (geometry == null || geometry.sorted() != reverse) { next = entry; break; }
                            var slot = arena.resolve(geometry, layer.visibility);
                            if (slot == null) { next = entry; break; }
                            int firstIndex = 0;
                            if (reverse) {
                                var sortedIndices = arena.resolveIndices(geometry, layer.visibility);
                                if (sortedIndices == null) { next = entry; break; }
                                firstIndex = sortedIndices.offset();
                            }
                            var origin = entry.getOrigin();
                            draws.appendIndexed(geometry.indexCount(), firstIndex, slot.offset(),
                                    origin.getX(), origin.getY(), origin.getZ(), cameraX, cameraY, cameraZ);
                            if (culling != null) {
                                culling.append(geometry.bounds(), draws.x(count), draws.y(count), draws.z(count));
                            }
                            count++;
                            last = vbo;
                        }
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
                        culled = record(layer, count, last, x, y, z, reuse);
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
                        nativeDraws += count;
                        submissions++;
                        layer.nativeDraws += count;
                        layer.submissions++;
                        if (culled) cullSubmissions++;
                        if (reuse) {
                            reusedRuns++;
                            reusedDraws += count;
                        } else if (candidate != null && next == null && !hasOriginal()) {
                            candidate.publish(layer.visibility.epoch(), cameraX, cameraY, cameraZ, count, last, x, y, z);
                        }
                    } catch (RuntimeException failure) {
                        disabled = true;
                        useNative = false;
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
            if (!frames.canOwnStage() || glGetInteger(GL_CURRENT_PROGRAM) != layer.shader.original().getId()) return false;
            var target = layer.target;
            return target.isCurrent() && glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == target.framebuffer();
        }

        private RenderSection takeSection() {
            if (!hasSection()) throw new NoSuchElementException();
            RenderSection entry;
            if (next != null) {
                entry = next;
                next = null;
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

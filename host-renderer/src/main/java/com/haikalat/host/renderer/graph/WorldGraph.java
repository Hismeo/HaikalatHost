package com.haikalat.host.renderer.graph;

import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.api.interop.Targets;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.composite.CompositePlan;
import com.haikalat.host.renderer.graph.pipeline.Recorder;
import com.haikalat.host.renderer.graph.pipeline.IndirectWork;
import com.haikalat.host.renderer.graph.pipeline.MaterialRuns;
import com.haikalat.host.renderer.graph.pipeline.OutlineRuns;
import com.haikalat.host.renderer.graph.submit.GraphicsState;
import com.haikalat.host.renderer.graph.target.TargetSet;
import com.haikalat.host.renderer.model.GlyphPlayback;
import com.haikalat.host.renderer.resource.material.Programs;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.resource.mesh.BillboardStream;
import com.haikalat.host.renderer.resource.mesh.GeometryBuffer;
import com.haikalat.host.renderer.resource.mesh.StreamBuffer;
import com.haikalat.host.renderer.resource.mesh.RigidMeshes;
import com.haikalat.host.renderer.runtime.FrameCoordinator;
import com.kaleblangley.haikalat.backend.shader.ShaderProgram;
import com.kaleblangley.haikalat.backend.texture.Sampler;
import com.kaleblangley.haikalat.backend.state.HostGlState;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.device.GlRenderDevice;
import com.kaleblangley.haikalat.core.graph.HostPassPipeline;
import com.kaleblangley.haikalat.core.graph.RenderGraph;
import com.kaleblangley.haikalat.core.presentation.PresentationTarget;
import com.kaleblangley.haikalat.rendering.geometry.IndexedDraw;
import com.kaleblangley.haikalat.rendering.geometry.IndexedGeometryStorage.DrawRange;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import static org.lwjgl.opengl.GL46C.*;

/**
 * A segment ends where another renderer must observe the result. Group adjacent commands
 * by stage and target. Plans never retain a frame input, mesh, or callback across views.
 */
public final class WorldGraph implements AutoCloseable {
    private final FrameCoordinator frames;
    private final Counters counts;
    private final GlRenderDevice device = new GlRenderDevice();
    private final GraphicsState state = new GraphicsState();
    private final TargetSet leases = new TargetSet();
    private final RenderOptions.Stream streamMode;
    private final boolean deferred;
    private final StreamBuffer stream = StreamBuffer.dynamic();
    private final GeometryBuffer geometry;
    private final GlyphPlayback glyphs = new GlyphPlayback();
    private final GlyphPlayback.Sink sheets = this::sheet;
    private final RigidMeshes models;
    private final BillboardStream particles,weather;
    private final Programs programs = new Programs();
    private final Sampler nearest = Sampler.nearestRepeat();
    private final Matrix4f offsetView = new Matrix4f();
    private final Matrix4f identity = new Matrix4f();
    private final CompositePlan outline = new CompositePlan(true,programs,stream.vao());
    private final CompositePlan transparency = new CompositePlan(false,programs,stream.vao());
    private final ArrayList<Plan> plans = new ArrayList<>();
    private final Segment[] pages = {new Segment(), new Segment()};
    private Segment segment;
    private final Vector4f fogColor = new Vector4f();
    private Targets targets;
    private String stage;
    private boolean shared, modelsPrepared;
    private final MaterialRuns runs = new MaterialRuns();
    private final OutlineRuns masks = new OutlineRuns();

    public WorldGraph(FrameCoordinator frames, Counters counts, RenderOptions options) {
        this.streamMode = options.stream();
        geometry = new GeometryBuffer(options, counts);
        this.models = options.gpuModels() ? new RigidMeshes(counts) : null;
        this.particles=options.gpuParticles() ? new BillboardStream(stream,counts,false) : null;
        this.weather=options.gpuWeather() ? new BillboardStream(stream,counts,true) : null;
        this.deferred = options.deferredWorld();
        this.frames = frames;
        this.counts = counts;
    }

    public int texture(int key) { return targets.texture(key); }

    public GeometryBuffer geometry() { return geometry; }

    public void begin(FrameInput frame, Targets targets, int slot) {
        frames.checkThread();
        if (segment != null) throw new IllegalStateException("World graph already active");
        segment = pages[slot];
        geometry.begin(slot);
        stream.using(geometry);
        if (models != null) models.using(geometry);
        if (particles != null) particles.using(geometry);
        if (weather != null) weather.using(geometry);
        if (models != null && !modelsPrepared) {
            programs.get("entity/rigid");
            models.prepare();
            modelsPrepared = true;
        }
        this.targets = targets;
        stream.begin(counts, streamMode);
        segment.view.set(frame.view());
        segment.projection.set(frame.projection());
        segment.light = texture(frame.lightmap());
        stage = "PREPARE";
    }

    public void end() {
        writable();
        shared = false;
        clearCommands();
        targets = null;
        segment = null;
        geometry.end();
        stream.end();
    }

    public void stage(String name) {
        writable();
        if (shared) throw new IllegalStateException("Shared batch outlived " + stage);
        consume();
        stage = name;
    }
    public Programs programs() { return programs; }
    public int light() { return segment.light; }
    public Matrix4fc view() { return segment.view; }
    public Matrix4fc projection() { return segment.projection; }
    public void refresh(FrameInput frame) {
        frames.checkView();
        int nextLight = texture(frame.lightmap());
        if (pending() && (!segment.view.equals(frame.view()) || !segment.projection.equals(frame.projection()) || segment.light != nextLight))
            submit();
        segment.view.set(frame.view());
        segment.projection.set(frame.projection());
        segment.light = nextLight;
    }

    public boolean pending() { return !segment.work.isEmpty() || geometry.pending() || shared && segment.usedBlocks > 0; }
    public boolean bound() { return !segment.work.isEmpty() || !shared && geometry.pending(); }
    public Target target(Slot slot) { return targets.require(slot); }

    /** Like a shared vertex consumer, accumulate CPU geometry until a draw boundary. Attachments
     * are selected only when the batch ends. A real external draw can split this batch in place. */
    public void beginShared() {
        if (shared) throw new IllegalStateException("Nested shared batch");
        submit(); // Clear and depth copy are visible to the first callback.
        shared = true;
    }

    public void endShared() {
        writable();
        if (!shared) throw new IllegalStateException("No shared batch");
        try {
            if (deferred) {
                // Seal every range and target at the actual end of the shared batch.
                // An unverified listener still observes this prefix before its first instruction.
                consume();
                bindShared();
            } else submit();
        } finally {
            shared = false;
        }
    }

    private void bindShared() {
        Fog runFog = null;
        for (int i = 0; i < segment.usedBlocks; i++) {
            Dynamic batch = segment.blocks.get(i);
            if (batch.length == 0) continue;
            Slot slot = batch.slot;
            if (runFog != batch.fog) {
                flushRuns();
                flushMasks();
                runFog = batch.fog;
            }
            if (slot == Slot.OUTLINE) {
                // Keep the existing material ordering on MAIN, including shadow boundaries.
                flushRuns();
                if (!targets.outlines()) {
                    if (batch.resident) models.omit(batch.first,batch.length);
                    continue;
                }
                if (masks.defer(i,batch.style,batch.gpuTexture,targets)) continue;
                flushMasks();
            } else if (masks.size() != 0 && !masks.independent(slot,batch.style,batch.gpuTexture,segment.light)) {
                flushRuns();
                flushMasks();
            }
            if (slot == Slot.MAIN && !batch.style.fan() && runs.add(i, batch.style, batch.texture, batch.overlay)) continue;
            flushRuns();
            if (slot == Slot.ITEMS && !targets.separateTransparency()) slot = Slot.MAIN;
            if (batch.resident) orderResident(batch);
            append(slot, 2, batch);
        }
        flushRuns();
        flushMasks();
    }

    private void flushMasks() {
        if (masks.size() == 0) return;
        for (int i = 0; i < masks.size(); i++) {
            Dynamic batch = segment.blocks.get(masks.block(i));
            if (batch.resident) orderResident(batch);
            appendShared(batch);
        }
        masks.clear();
    }

    private void appendShared(Dynamic batch) {
        // Deferring a mask may expose consecutive draws on either target. Join only the
        // command spans, keeping every indirect command's own base instance and draw order.
        if (masks.size() != 0 && batch.resident && !segment.work.isEmpty()
                && segment.work.getLast() instanceof Dynamic previous && previous.slot == batch.slot
                && batch.follows(previous) && previous.texture == batch.texture && previous.gpuTexture == batch.gpuTexture
                && previous.overlay == batch.overlay && previous.indexOffset + previous.indexCount == batch.indexOffset) {
            previous.indexCount += batch.indexCount;
        } else append(batch.slot,2,batch);
    }

    private void orderResident(Dynamic batch) {
        batch.indexOffset=models.commandCount();
        models.order(batch.first,batch.length);
        batch.indexCount=models.commandCount()-batch.indexOffset;
    }

    private void flushRuns() {
        if (runs.size() == 0) return;
        for (int g = 0; g < runs.size(); g++) {
            int i = runs.first(g);
            while (i >= 0) {
                Dynamic head = segment.blocks.get(i);
                if (head.resident) {
                    head.indexOffset = models.commandCount();
                    do {
                        Dynamic b = segment.blocks.get(i);
                        models.order(b.first, b.length);
                        i = runs.next(i);
                    } while (i >= 0 && segment.blocks.get(i).resident);
                    head.indexCount = models.commandCount() - head.indexOffset;
                } else if (runs.next(i) >= 0 && !segment.blocks.get(runs.next(i)).resident) {
                    head.indexOffset = stream.indexCount();
                    do {
                        Dynamic b = segment.blocks.get(i);
                        stream.include(b.first,b.length);
                        i = runs.next(i);
                    } while (i >= 0 && !segment.blocks.get(i).resident);
                    head.indexCount = stream.indexCount() - head.indexOffset;
                } else i = runs.next(i);
                appendShared(head);
            }
        }
        runs.clear();
    }

    public void clear(Slot slot, float r, float g, float b, float a) {
        attachment(slot, cmd -> cmd.depthMask(true).clearColor(r, g, b, a).clear(true, true));
        segment.clearsAttachments = true;
    }

    public void copyDepth(Slot slot) {
        writable();
        Target from = target(Slot.MAIN), to = target(slot);
        // Core unbinds both framebuffers after a blit. Later draws in this same pass must
        // resume on the destination even when the graph does not need another node.
        attachment(slot, cmd -> cmd.blitFramebuffer(from.framebuffer(), to.framebuffer(),
                from.width(), from.height(), to.width(), to.height(), GL_DEPTH_BUFFER_BIT, GL_NEAREST)
                .bindFramebuffer(GL_FRAMEBUFFER, to.framebuffer()));
    }

    private void attachment(Slot slot, Recorder operation) {
        if (shared) throw new IllegalStateException("Attachment change in a shared batch");
        consume();
        append(slot, 0, operation, 0);
    }

    public void record(Slot slot, int textureUnits, Recorder operation) {
        if (shared) throw new IllegalStateException("Immediate command in a shared batch");
        consume();
        append(slot, textureUnits, operation);
    }

    private void append(Slot slot, int textureUnits, Recorder operation) {
        append(slot, textureUnits, operation, operation.effects());
    }

    private void append(Slot slot, int textureUnits, Recorder operation, int writes) {
        writable();
        if (textureUnits < 0 || textureUnits > 12) throw new IllegalArgumentException("Invalid sampler count");
        segment.units = Math.max(segment.units, textureUnits);
        Pass pass = segment.usedSpans == 0 ? null : segment.spans.get(segment.usedSpans - 1);
        if (pass == null || pass.slot != slot || !stage.equals(pass.name)) {
            if (segment.usedSpans == segment.spans.size()) segment.spans.add(new Pass());
            pass = segment.spans.get(segment.usedSpans++);
            pass.name = stage;
            pass.slot = slot;
            pass.target = leases.borrow(targets, slot);
            pass.start = segment.work.size();
            pass.effects = 0;
        }
        if (operation instanceof Recorder.Indirect indirect) {
            if (pass.indirect != null) throw new IllegalStateException("Two indirect tables in one world pass");
            pass.indirect = indirect;
        }
        pass.effects |= writes;
        segment.effects |= writes;
        segment.work.add(operation);
        pass.end = segment.work.size();
    }

    /** Consume only sealed value ranges. The backing bytes stay on this CPU page through upload. */
    public void consume() {
        if (!geometry.pending()) return;
        writable();
        int count = geometry.seal();
        try {
            for (int i = 0; i < count; i++) accept(geometry.run(i));
        } finally {
            geometry.consumed();
        }
    }

    private Dynamic material(Slot slot, Style style, int texture, Fog fog, int first, int length) {
        if (segment.blocks.size() == segment.usedBlocks) segment.blocks.add(new Dynamic());
        var batch = segment.blocks.get(segment.usedBlocks++);
        if (!shared && slot == Slot.ITEMS && !targets.separateTransparency()) slot = Slot.MAIN;
        batch.slot = slot;
        batch.texture = texture;
        batch.gpuTexture = texture(texture);
        batch.style = style;
        batch.fog = fog;
        batch.first = first;
        batch.length = length;
        batch.indexCount = 0;
        return batch;
    }

    private void sheet(Style style, int key, Fog fog, int first, int length) {
        var batch = material(Slot.MAIN, style, key, fog, first, length);
        batch.opacity = 1;
        batch.overlay = 0;
        batch.resident = false;
        batch.billboard = null;
        if (!shared) append(Slot.MAIN, 2, batch);
    }

    private void accept(GeometryBuffer.Run range) {
        if (range.storage() == GeometryBuffer.Storage.TEXT) {
            glyphs.emit(range.text(), targets, stream, sheets);
            return;
        }
        var batch = material(range.slot(), range.style(), range.texture(), range.fog(), range.first(), range.length());
        batch.opacity = range.opacity();
        batch.overlay = range.overlay();
        batch.resident = range.storage() == GeometryBuffer.Storage.MODEL;
        batch.billboard = switch (range.storage()) {
            case PARTICLE -> particles;
            case WEATHER -> weather;
            default -> null;
        };
        if (batch.billboard != null) {
            if (shared) throw new IllegalStateException("Instanced particles in a shared batch");
            batch.indexOffset = batch.billboard.order(batch.first, batch.length);
        } else if (batch.resident) {
            if (!shared) orderResident(batch);
        } else {
            if (batch.style.fan() ? batch.length < 3 : batch.length % 4 != 0)
                throw new IllegalStateException("Incomplete " + batch.style + " at " + stage + ": " + batch.length);
            if ((batch.style == Style.TRANSPARENT || batch.style == Style.BANNER_PATTERN) && batch.length > 4) {
                batch.indexOffset = stream.indexCount();
                stream.includeSorted(batch.first, batch.length);
                batch.indexCount = stream.indexCount() - batch.indexOffset;
            }
        }
        if (!shared) append(batch.slot, 2, batch);
    }

    public void uniforms(CommandBuffer cmd, ShaderProgram program, Fog fog) {
        uniforms(cmd, program, fog, segment.view);
    }

    public void uniforms(CommandBuffer cmd, ShaderProgram program, Fog fog, Matrix4f transform) {
        cmd.setUniformMat4(program, "View", transform).setUniformMat4(program, "Projection", segment.projection);
        if (program.hasUniform("FogColor")) {
            cmd.setUniformVec4(program, "FogColor", fogColor.set(fog.red(), fog.green(), fog.blue(), 1f))
                    .setUniformVec2(program, "FogRange", fog.start(), fog.end())
                    .trySetUniformInt(program, "Cylinder", fog.cylindrical() ? 1 : 0);
        }
    }

    private final class Dynamic implements Recorder {
        Slot slot;
        Style style;
        Fog fog;
        int first, length, texture, gpuTexture, indexOffset, indexCount, overlay;
        float opacity;
        boolean resident;
        BillboardStream billboard;

        @Override public int effects() {
            return GEOMETRY | (style.blend == Style.Blend.NONE ? 0 : BLEND_PARAMETERS)
                    | (resident || billboard!=null ? INDIRECT_BUFFER : 0);
        }

        @Override public void record(CommandBuffer cmd) { record(cmd,null,true); }

        private boolean follows(Dynamic previous) {
            return previous != null && previous.style == style && previous.resident == resident
                    && previous.fog == fog;
        }

        private void record(CommandBuffer cmd, Dynamic previous, boolean last) {
            // Only an adjacent draw in this span can inherit state. Texture, overlay
            // and index layout may still vary within one material.
            String shader=resident ? (style==Style.OUTLINE ? "entity/rigid_mask" : "entity/rigid")
                    : billboard!=null ? billboard.shader() : style.shader;
            var program = programs.get(shader);
            boolean point = style.nearest();
            if (previous == null) {
                cmd.bindShader(program);
                style.raster(cmd);
                boolean offset = style == Style.DECAL || style == Style.OFFSET_MODEL || style == Style.ARMOR_GLINT;
                if (style.eyeSpaceSky()) uniforms(cmd, program, fog, identity);
                else uniforms(cmd, program, fog, offset ? offsetView.set(segment.view).scale(.99975586f) : segment.view);
                if (point) cmd.bindSampler(0, nearest);
                if (segment.light > 0 && style.light) cmd.bindTexture(1, segment.light);
                cmd.trySetUniformInt(program, "Lit", segment.light > 0 && style.light ? 1 : 0);
            }
            if (previous == null || !resident && (indexCount == 0) != (previous.indexCount == 0)) {
                cmd.bindVertexArray(resident ? models.vao() : billboard!=null ? billboard.vao() :
                        indexCount == 0 ? stream.vao() : stream.orderedVao());
            }
            if (style.eyeSpaceSky() && (previous == null || opacity != previous.opacity)) {
                cmd.setUniformFloat(program, "Opacity", opacity);
            }
            if (texture != 0 && (previous == null || previous.gpuTexture != gpuTexture)) cmd.bindTexture(0, gpuTexture);
            if (previous == null || (previous.texture == 0) != (texture == 0)) {
                cmd.trySetUniformInt(program, "Textured", texture == 0 ? 0 : 1);
            }
            if (style.shader.equals("entity/model") && (previous == null || previous.overlay != overlay)) {
                cmd.setUniformInt(program,"Overlay",overlay);
            }
            boolean border = style == Style.BORDER || style == Style.BORDER_DEPTH;
            boolean sign = style == Style.SIGN_TEXT || style == Style.SIGN_GLYPH;
            if (border) cmd.setUniformFloat(program, "Opacity", opacity).custom(state::beginBorderOffset);
            else if (sign) cmd.custom(state::beginTextOffset);
            else if (style==Style.WATER_MASK) cmd.custom(state::beginWaterMask);
            if (resident) models.record(cmd,indexOffset,indexCount);
            else if (billboard!=null) billboard.record(cmd,indexOffset);
            else if (style.fan()) cmd.drawArrays(GL_TRIANGLE_FAN, first, length);
            else cmd.drawIndexed(new IndexedDraw(IndexedDraw.Topology.TRIANGLES, IndexedDraw.IndexType.UINT32,
                    indexCount == 0 ? new DrawRange(0, first, length / 4 * 6) : new DrawRange(indexOffset + stream.indexBase(), 0, indexCount)));
            if (border || sign) cmd.custom(GraphicsState::endOffset);
            else if (style==Style.WATER_MASK) cmd.custom(state::endWaterMask);
            if (last && point) cmd.bindSampler(0, null);
        }
    }

    private void recordSpan(Segment submitted, int index, CommandBuffer cmd) {
        var span = submitted.spans.get(index);
        if ((span.effects & Recorder.BLEND_PARAMETERS) != 0) cmd.blendEquation(GL_FUNC_ADD);
        Dynamic previous = null;
        for (int j = span.start; j < span.end; j++) {
            var op = submitted.work.get(j);
            if (op instanceof Dynamic current) {
                boolean last = j + 1 == span.end || !(submitted.work.get(j+1) instanceof Dynamic next && next.follows(current));
                current.record(cmd, previous, last);
                previous = last ? null : current;
            } else {
                op.record(cmd);
                previous = null;
            }
        }
    }

    private enum Access { GRAPHICS, INDIRECT, COMPUTE_INDIRECT }

    private static final class Pass {
        String name;
        Slot slot;
        PresentationTarget target;
        int start, end, effects;
        Recorder.Indirect indirect;
        Access access() {
            return indirect == null ? Access.GRAPHICS :
                    indirect.needsUpdate() ? Access.COMPUTE_INDIRECT : Access.INDIRECT;
        }
    }

    /** A page may be recycled only after Core finishes recording and executing every pass. */
    private static final class Segment {
        final ArrayList<Pass> spans = new ArrayList<>();
        final ArrayList<Recorder> work = new ArrayList<>();
        final ArrayList<Dynamic> blocks = new ArrayList<>();
        final ArrayList<IndirectWork> culling = new ArrayList<>(8);
        final Matrix4f view = new Matrix4f(), projection = new Matrix4f();
        int light, usedBlocks, usedSpans, units, effects, storageBindings;
        boolean sealed, clearsAttachments;
    }

    private void writable() {
        frames.checkThread();
        if (segment == null || segment.sealed) throw new IllegalStateException("No writable graph interval");
    }

    private final class Plan implements AutoCloseable {
        private Segment recording;
        final RenderGraph graph;
        final HostPassPipeline[] pipelines = new HostPassPipeline[segment.usedSpans];
        final Slot[] slots = new Slot[segment.usedSpans];
        final String[] stages = new String[segment.usedSpans];
        final Access[] accesses = new Access[segment.usedSpans];
        private int indirectPasses, updates;
        final PresentationTarget[] bindings = new PresentationTarget[segment.usedSpans];

        Plan(PresentationTarget main) {
            // The client can own a single elapsed-time query across all world submissions.
            graph = RenderGraph.withoutGpuTiming(main.width(), main.height());
            String dependency = null;
            try {
                for (int i = 0; i < slots.length; i++) {
                    final int index = i;
                    var pass = segment.spans.get(i);
                    slots[i] = pass.slot;
                    stages[i] = pass.name;
                    String name = pass.name + "_" + pass.slot + "_" + i;
                    String targetName = pass.slot.name();
                    bindings[i] = pass.target;
                    graph.importPresentationTarget(targetName, pass.target);
                    var pipe = pipelines[i] = new HostPassPipeline();
                    pipe.stage(List.of(new HostPassPipeline.Pass(name,
                            (target, cmd) -> recordSpan(submitted(), index, cmd))));
                    pipe.publish();
                    Access access = accesses[i] = pass.access();
                    String commands = "commands_" + name;
                    if (access == Access.COMPUTE_INDIRECT) {
                        String update = "filter_" + name;
                        var producer = graph.addPass(update).computeOnly().readWritesStorageBuffer(commands);
                        if (dependency != null) producer.dependsOn(dependency);
                        producer.execute((resources, cmd) -> submitted().spans.get(index).indirect.update(cmd));
                        dependency = update;
                        updates++;
                    }
                    var builder = graph.addPass(name).writeToPresentationTarget(targetName).noClear();
                    if (access != Access.GRAPHICS) {
                        builder.readsIndirectBuffer(commands);
                        indirectPasses++;
                    }
                    if (dependency != null) builder.dependsOn(dependency);
                    builder.execute((resources, cmd) -> pipe.recordInto(submitted().spans.get(index).target, cmd));
                    dependency = name;
                }
                graph.sealTopology();
            } catch (RuntimeException | Error error) {
                close();
                throw error;
            }
        }

        boolean matches(PresentationTarget main) {
            if (slots.length != segment.usedSpans || graph.width() != main.width() || graph.height() != main.height()) return false;
            for (int i = 0; i < segment.usedSpans; i++) {
                var pass = segment.spans.get(i);
                if (pass.slot != slots[i] || !pass.name.equals(stages[i]) || pass.access() != accesses[i]) return false;
            }
            return true;
        }

        private Segment submitted() {
            frames.checkThread();
            if (recording == null || !recording.sealed) throw new IllegalStateException("Expired graph interval");
            return recording;
        }

        void execute(PresentationTarget main, Segment submitted) {
            if (recording != null || !submitted.sealed) throw new IllegalStateException("Invalid graph submission");
            for (int i = 0; i < submitted.usedSpans; i++) {
                var target = submitted.spans.get(i).target;
                if (target != bindings[i]) {
                    graph.importPresentationTarget(slots[i].name(), target);
                    bindings[i] = target;
                }
            }
            recording = submitted;
            try {
                graph.execute(device, main);
            } finally {
                recording = null;
            }
            counts.indirectPasses += indirectPasses;
            counts.indirectUpdates += updates;
        }

        @Override public void close() {
            graph.close();
            for (var p : pipelines) if (p != null) p.close();
        }
    }

    private Plan plan(PresentationTarget main) {
        for (int i = 0; i < plans.size(); i++) {
            Plan p = plans.get(i);
            if (p.matches(main)) return p;
        }
        if (plans.size() >= 48) plans.removeFirst().close();
        Plan p = new Plan(main);
        plans.add(p);
        counts.worldPlans++;
        return p;
    }

    private final IndirectWork.Clip clip = new IndirectWork.Clip();

    /** Indexed SSBO slots used by graphics commands, including frames with no compute work. */
    public void useStorageBinding(int slot) {
        writable();
        segment.storageBindings = Math.max(segment.storageBindings, slot);
    }

    public void withCulling(IndirectWork state) {
        writable();
        segment.culling.add(state);
    }

    private int prepareCulling() {
        clip.reset();
        int bindings = segment.storageBindings;
        for (int i = 0; i < segment.culling.size(); i++) {
            bindings = Math.max(bindings, segment.culling.get(i).prepare(clip));
        }
        return bindings;
    }

    public void composite(boolean mask) {
        submit();
        frames.submitting();
        int samplers=mask?1:12;
        boolean success=false;
        try {
            state.save(samplers, false, true, Recorder.GEOMETRY, false);
            try {
                device.invalidateState();
                (mask?outline:transparency).execute(targets,device);
                counts.submitted++;
                counts.trace.submit(mask ? "OUTLINE" : "COMPOSITE", mask ? "VERTICAL" : "COPY_COLOR", mask ? 3 : 2, 0);
            } finally {
                state.restore(samplers);
                device.invalidateState();
            }
            success=true;
        } finally {
            frames.completed(success);
        }
    }

    public void submit() {
        writable();
        // Consecutive external draws often have no Host geometry between them.
        // A closed, empty batch can still own a block slot that needs recycling.
        consume();
        if (segment.usedBlocks == 0 && segment.work.isEmpty()) return;
        if (shared) bindShared();
        if (segment.work.isEmpty()) {
            geometry.reset();
            clearCommands();
            return;
        }
        Target confirmed = frames.submitting();
        boolean success = false;
        try (var upload = geometry.lock()) {
            segment.sealed = true;
            var main = leases.borrow(confirmed, Slot.MAIN);
            int checked = 1 << Slot.MAIN.ordinal();
            for (int i = 0; i < segment.usedSpans; i++) {
                var p = segment.spans.get(i);
                int bit = 1 << p.slot.ordinal();
                var active = (checked & bit) == 0 ? leases.borrow(targets, p.slot) : leases.current(p.slot);
                if (p.target != active) throw new IllegalStateException("Stale " + p.slot);
                checked |= bit;
            }
            int bindings = prepareCulling();
            state.save(segment.units, segment.clearsAttachments, segment.clearsAttachments, segment.effects, bindings != 0);
            try (var boundary = bindings == 0 ? null : HostGlState.captureIndirectDrawBindings(1, bindings)) {
                stream.upload();
                if (models!=null) models.upload(stream);
                if (particles!=null) particles.upload(stream);
                if (weather!=null) weather.upload(stream);
                device.invalidateState();
                var submission = plan(main);
                submission.execute(main, segment);
                // Untimed graphs no longer poll GL queries after playback. Send clears and
                // terrain work to the driver once per batch, before the next external handoff.
                if (submission.indirectPasses > 0 || segment.clearsAttachments) glFlush();
                for (int i = 0; i < segment.culling.size(); i++) segment.culling.get(i).submitted();
                counts.submitted++;
                counts.trace.submit(segment.spans.getFirst().name, segment.spans.get(segment.usedSpans-1).name, segment.usedSpans, segment.work.size());
            } finally {
                state.restore(segment.units);
                device.invalidateState();
            }
            success = true;
        } finally {
            try { clearCommands(); }
            finally { frames.completed(success); }
        }
    }

    private void clearCommands() {
        segment.sealed = false;
        runs.clear();
        masks.clear();
        segment.culling.clear();
        segment.storageBindings = 0;
        segment.clearsAttachments = false;
        segment.work.clear();
        for (int i = 0; i < segment.usedSpans; i++) segment.spans.get(i).indirect = null;
        segment.usedSpans = segment.usedBlocks = segment.units = segment.effects = 0;
        stream.clear();
        if (models!=null) models.clear();
        if (particles!=null) particles.clear();
        if (weather!=null) weather.clear();
    }

    @Override public void close() {
        frames.checkThread();
        if (segment != null) throw new IllegalStateException("Closing an active graph");
        for (var plan : plans) plan.close();
        plans.clear();
        outline.close();
        transparency.close();
        programs.close();
        nearest.close();
        if (models!=null) models.close();
        if (particles!=null) particles.close();
        if (weather!=null) weather.close();
        stream.close();
        geometry.close();
    }
}

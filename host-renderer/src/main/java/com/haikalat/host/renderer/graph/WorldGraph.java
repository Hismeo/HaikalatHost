package com.haikalat.host.renderer.graph;

import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.Sprite;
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
import com.haikalat.host.renderer.graph.submit.GraphicsState;
import com.haikalat.host.renderer.graph.target.TargetSet;
import com.haikalat.host.renderer.resource.material.Programs;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.resource.mesh.BillboardStream;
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
import org.joml.Vector3fc;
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
    private final StreamBuffer stream = new StreamBuffer();
    private final RigidMeshes models;
    private final BillboardStream particles,weather;
    private final Programs programs = new Programs();
    private final Sampler nearest = Sampler.nearestRepeat();
    private final Matrix4f offsetView = new Matrix4f();
    private final Matrix4f identity = new Matrix4f();
    private final CompositePlan outline = new CompositePlan(true,programs,stream.vao());
    private final CompositePlan transparency = new CompositePlan(false,programs,stream.vao());
    private final ArrayList<Plan> plans = new ArrayList<>();
    private final ArrayList<Pass> spans = new ArrayList<>();
    private final ArrayList<Recorder> work = new ArrayList<>();
    private final ArrayList<Dynamic> blocks = new ArrayList<>();
    private final Matrix4f view = new Matrix4f(), projection = new Matrix4f();
    private final Vector4f fogColor = new Vector4f();
    private Targets targets;
    private String stage;
    private int light, usedBlocks, usedSpans, units, effects;
    private Dynamic current;
    private boolean shared, modelsPrepared;
    private final MaterialRuns runs = new MaterialRuns();

    public WorldGraph(FrameCoordinator frames, Counters counts, RenderOptions options) {
        this.streamMode = options.stream();
        this.models = options.gpuModels() ? new RigidMeshes(counts) : null;
        this.particles=options.gpuParticles() ? new BillboardStream(stream,counts,false) : null;
        this.weather=options.gpuWeather() ? new BillboardStream(stream,counts,true) : null;
        this.deferred = options.deferredWorld();
        this.frames = frames;
        this.counts = counts;
    }

    public void begin(FrameInput frame, Targets targets) {
        if (models != null && !modelsPrepared) {
            programs.get("entity/rigid");
            models.prepare();
            modelsPrepared = true;
        }
        this.targets = targets;
        stream.begin(counts, streamMode);
        view.set(frame.view());
        projection.set(frame.projection());
        light = frame.lightmap();
        stage = "PREPARE";
    }

    public void end() {
        shared = false;
        reset();
        targets = null;
        stream.end();
    }

    public void stage(String name) {
        if (shared) throw new IllegalStateException("Shared batch outlived " + stage);
        endBatch();
        stage = name;
    }
    public Programs programs() { return programs; }
    public int light() { return light; }
    public Matrix4fc view() { return view; }
    public Matrix4fc projection() { return projection; }
    public void refresh(FrameInput frame) {
        frames.checkView();
        if (pending() && (!view.equals(frame.view()) || !projection.equals(frame.projection()) || light!=frame.lightmap()))
            submit();
        view.set(frame.view());
        projection.set(frame.projection());
        light = frame.lightmap();
    }

    public boolean pending() { return !work.isEmpty() || current != null || shared && usedBlocks > 0; }
    public boolean bound() { return !work.isEmpty() || !shared && current != null; }
    public Target target(Slot slot) { return targets.require(slot); }

    /** Like a shared vertex consumer, accumulate CPU geometry until a draw boundary. Attachments
     * are selected only when the batch ends. A real external draw can split this batch in place. */
    public void beginShared() {
        if (shared) throw new IllegalStateException("Nested shared batch");
        submit(); // Clear and depth copy are visible to the first callback.
        shared = true;
    }

    public void endShared() {
        if (!shared) throw new IllegalStateException("No shared batch");
        try {
            if (deferred) {
                // Seal every range and target at the actual end of the shared batch.
                // An unverified listener still observes this prefix before its first instruction.
                endBatch();
                bindShared();
            } else submit();
        } finally {
            shared = false;
        }
    }

    private void bindShared() {
        Fog runFog = null;
        for (int i = 0; i < usedBlocks; i++) {
            Dynamic batch = blocks.get(i);
            if (batch.length == 0) continue;
            Slot slot = batch.slot;
            if (runFog != batch.fog) {
                flushRuns();
                runFog = batch.fog;
            }
            if (slot == Slot.MAIN && !batch.style.fan() && runs.add(i, batch.style, batch.texture, batch.overlay)) continue;
            flushRuns();
            if (slot == Slot.OUTLINE && !targets.outlines()) {
                if (batch.resident) models.omit(batch.first,batch.length);
                continue;
            }
            if (slot == Slot.ITEMS && !targets.separateTransparency()) slot = Slot.MAIN;
            if (batch.resident) orderResident(batch);
            append(slot, 2, batch);
        }
        flushRuns();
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
                Dynamic head = blocks.get(i);
                if (head.resident) {
                    head.indexOffset = models.commandCount();
                    do {
                        Dynamic b = blocks.get(i);
                        models.order(b.first, b.length);
                        i = runs.next(i);
                    } while (i >= 0 && blocks.get(i).resident);
                    head.indexCount = models.commandCount() - head.indexOffset;
                } else if (runs.next(i) >= 0 && !blocks.get(runs.next(i)).resident) {
                    head.indexOffset = stream.indexCount();
                    do {
                        Dynamic b = blocks.get(i);
                        stream.include(b.first,b.length);
                        i = runs.next(i);
                    } while (i >= 0 && !blocks.get(i).resident);
                    head.indexCount = stream.indexCount() - head.indexOffset;
                } else i = runs.next(i);
                append(Slot.MAIN, 2, head);
            }
        }
        runs.clear();
    }

    public void clear(Slot slot, float r, float g, float b, float a) {
        clearsAttachments = true;
        attachment(slot, cmd -> cmd.depthMask(true).clearColor(r, g, b, a).clear(true, true));
    }

    public void copyDepth(Slot slot) {
        Target from = target(Slot.MAIN), to = target(slot);
        // Core unbinds both framebuffers after a blit. Later draws in this same pass must
        // resume on the destination even when the graph does not need another node.
        attachment(slot, cmd -> cmd.blitFramebuffer(from.framebuffer(), to.framebuffer(),
                from.width(), from.height(), to.width(), to.height(), GL_DEPTH_BUFFER_BIT, GL_NEAREST)
                .bindFramebuffer(GL_FRAMEBUFFER, to.framebuffer()));
    }

    private void attachment(Slot slot, Recorder operation) {
        if (shared) throw new IllegalStateException("Attachment change in a shared batch");
        endBatch();
        append(slot, 0, operation, 0);
    }

    public void record(Slot slot, int textureUnits, Recorder operation) {
        if (shared) throw new IllegalStateException("Immediate command in a shared batch");
        endBatch();
        append(slot, textureUnits, operation);
    }

    private void append(Slot slot, int textureUnits, Recorder operation) {
        append(slot, textureUnits, operation, operation.effects());
    }

    private void append(Slot slot, int textureUnits, Recorder operation, int writes) {
        if (textureUnits < 0 || textureUnits > 12) throw new IllegalArgumentException("Invalid sampler count");
        units = Math.max(units, textureUnits);
        Pass pass = usedSpans == 0 ? null : spans.get(usedSpans - 1);
        if (pass == null || pass.slot != slot || !stage.equals(pass.name)) {
            if (usedSpans == spans.size()) spans.add(new Pass());
            pass = spans.get(usedSpans++);
            pass.name = stage;
            pass.slot = slot;
            pass.target = leases.borrow(targets, slot);
            pass.start = work.size();
            pass.effects = 0;
        }
        if (operation instanceof Recorder.Indirect indirect) {
            if (pass.indirect != null) throw new IllegalStateException("Two indirect tables in one world pass");
            pass.indirect = indirect;
        }
        pass.effects |= writes;
        effects |= writes;
        work.add(operation);
        pass.end = work.size();
    }

    public void batch(Slot slot, Style style, int texture, Fog fog) {
        batch(slot, style, texture, fog, 1.0f);
    }

    public void batch(Slot slot, Style style, int texture, Fog fog, float opacity) {
        batch(slot,style,texture,fog,opacity,0);
    }

    public void batch(Slot slot,Style style,int texture,Fog fog,float opacity,int overlay) {
        if (!shared && slot == Slot.ITEMS && !targets.separateTransparency()) slot = Slot.MAIN;
        if (current != null && current.slot == slot && current.style == style && current.texture == texture
                && current.fog == fog && !style.fan() && current.opacity == opacity && current.overlay == overlay) return;
        endBatch();
        if (blocks.size() == usedBlocks) blocks.add(new Dynamic());
        current = blocks.get(usedBlocks++);
        current.slot = slot;
        current.texture = texture;
        current.style = style;
        current.fog = fog;
        current.opacity = opacity;
        current.overlay = overlay;
        current.resident = false;
        current.billboard=switch (style) {
            case PARTICLE, SMOKE -> particles;
            case RAIN, RAIN_DEPTH -> weather;
            default -> null;
        };
        current.first=current.billboard!=null ? current.billboard.size() : stream.size();
        current.indexCount = 0;
    }

    public boolean gpuParticles() { return particles != null; }
    public boolean gpuWeather() { return weather != null; }

    public void column(float x0,float z0,float x1,float z1,float top,float bottom,
                       float u0,float v0,float u1,float v1,int tint,int light) {
        if (shared || current==null || weather==null || current.billboard!=weather)
            throw new IllegalStateException("No weather material");
        weather.column(x0,z0,x1,z1,top,bottom,u0,v0,u1,v1,tint,light);
    }

    public void billboard(float x, float y, float z, float size, Vector3fc a, Vector3fc b, int tint, int light,
                          float u0, float v0, float u1, float v1) {
        if (shared || current == null || particles == null || current.billboard != particles) throw new IllegalStateException("No particle material");
        particles.add(x, y, z, size, a, b, tint, light, u0, v0, u1, v1);
    }

    public boolean acceptsModel() {
        if (models==null || current==null) return false;
        if (current.slot==Slot.OUTLINE) return current.style==Style.OUTLINE;
        return current.slot==Slot.MAIN && switch(current.style) {
            case ITEM, SOLID, MODEL, OFFSET_MODEL, EMISSIVE -> true;
            default -> false;
        };
    }

    public boolean model(Geometry shape, Sprite atlas, Matrix4fc pose, Matrix4fc basis,
                         int tint, int light, boolean dark) {
        if (!acceptsModel()) return false;
        int start = models.size();
        if (!models.add(shape,atlas,pose,current.style.light ? basis : null,tint,light,dark)) return false;
        if (!current.resident) switchStorage(true,start);
        return true;
    }

    private void switchStorage(boolean resident, int start) {
        Dynamic old = current;
        if (old.resident || old.first != stream.size()) {
            endBatch();
            batch(old.slot,old.style,old.texture,old.fog,old.opacity,old.overlay);
        }
        current.resident=resident;
        current.first=start;
    }

    public void vertex(float x, float y, float z, int rgba, float u, float v, int packedLight) {
        if (current == null || current.billboard!=null) throw new IllegalStateException("No vertex material");
        if (current.resident) switchStorage(false,stream.size());
        stream.vertex(x, y, z, rgba, u, v, packedLight);
    }

    public void endBatch() {
        if (current == null) return;
        Dynamic batch = current;
        current = null;
        if (batch.billboard!=null) {
            batch.length = batch.billboard.size() - batch.first;
            if (batch.length > 0) {
                batch.indexOffset = batch.billboard.order(batch.first, batch.length);
                append(batch.slot, 2, batch);
            }
            return;
        }
        if (batch.resident) {
            batch.length = models.size()-batch.first;
            if (!shared) {
                // An immediate atlas or item run is already in physical draw order.
                orderResident(batch);
                append(batch.slot,2,batch);
            }
            return;
        }
        batch.length = stream.size() - batch.first;
        if (batch.length == 0) return;
        if (batch.style.fan() ? batch.length < 3 : batch.length % 4 != 0) {
            throw new IllegalStateException("Incomplete " + batch.style + " at " + stage + ": " + batch.length);
        }
        if ((batch.style == Style.TRANSPARENT || batch.style == Style.BANNER_PATTERN) && batch.length > 4) {
            batch.indexOffset = stream.indexCount();
            stream.includeSorted(batch.first,batch.length);
            batch.indexCount = stream.indexCount() - batch.indexOffset;
        }
        if (!shared) append(batch.slot, 2, batch);
    }

    public void uniforms(CommandBuffer cmd, ShaderProgram program, Fog fog) {
        uniforms(cmd, program, fog, view);
    }

    public void uniforms(CommandBuffer cmd, ShaderProgram program, Fog fog, Matrix4f transform) {
        cmd.setUniformMat4(program, "View", transform).setUniformMat4(program, "Projection", projection);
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
        int first, length, texture, indexOffset, indexCount, overlay;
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
                else uniforms(cmd, program, fog, offset ? offsetView.set(view).scale(.99975586f) : view);
                if (point) cmd.bindSampler(0, nearest);
                if (light > 0 && style.light) cmd.bindTexture(1, light);
                cmd.trySetUniformInt(program, "Lit", light > 0 && style.light ? 1 : 0);
            }
            if (previous == null || !resident && (indexCount == 0) != (previous.indexCount == 0)) {
                cmd.bindVertexArray(resident ? models.vao() : billboard!=null ? billboard.vao() :
                        indexCount == 0 ? stream.vao() : stream.orderedVao());
            }
            if (style.eyeSpaceSky() && (previous == null || opacity != previous.opacity)) {
                cmd.setUniformFloat(program, "Opacity", opacity);
            }
            if (texture != 0 && (previous == null || previous.texture != texture)) cmd.bindTexture(0, texture);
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

    private void recordSpan(Pass span, CommandBuffer cmd) {
        if ((span.effects & Recorder.BLEND_PARAMETERS) != 0) cmd.blendEquation(GL_FUNC_ADD);
        Dynamic previous = null;
        for (int j = span.start; j < span.end; j++) {
            var op = work.get(j);
            if (op instanceof Dynamic current) {
                boolean last = j + 1 == span.end || !(work.get(j+1) instanceof Dynamic next && next.follows(current));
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

    private final class Plan implements AutoCloseable {
        final RenderGraph graph;
        final HostPassPipeline[] pipelines = new HostPassPipeline[usedSpans];
        final Slot[] slots = new Slot[usedSpans];
        final String[] stages = new String[usedSpans];
        final Access[] accesses = new Access[usedSpans];
        private int draws, updates;
        final PresentationTarget[] bindings = new PresentationTarget[usedSpans];

        Plan(PresentationTarget main) {
            graph = new RenderGraph(main.width(), main.height());
            String dependency = null;
            try {
                for (int i = 0; i < slots.length; i++) {
                    final int index = i;
                    var pass = spans.get(i);
                    slots[i] = pass.slot;
                    stages[i] = pass.name;
                    String name = pass.name + "_" + pass.slot + "_" + i;
                    String targetName = pass.slot.name();
                    bindings[i] = pass.target;
                    graph.importPresentationTarget(targetName, pass.target);
                    var pipe = pipelines[i] = new HostPassPipeline();
                    pipe.stage(List.of(new HostPassPipeline.Pass(name,
                            (target, cmd) -> recordSpan(spans.get(index),cmd))));
                    pipe.publish();
                    Access access = accesses[i] = pass.access();
                    String commands = "commands_" + name;
                    if (access == Access.COMPUTE_INDIRECT) {
                        String update = "filter_" + name;
                        var producer = graph.addPass(update).computeOnly().readWritesStorageBuffer(commands);
                        if (dependency != null) producer.dependsOn(dependency);
                        producer.execute((resources, cmd) -> spans.get(index).indirect.update(cmd));
                        dependency = update;
                        updates++;
                    }
                    var builder = graph.addPass(name).writeToPresentationTarget(targetName).noClear();
                    if (access != Access.GRAPHICS) {
                        builder.readsIndirectBuffer(commands);
                        draws++;
                    }
                    if (dependency != null) builder.dependsOn(dependency);
                    builder.execute((resources, cmd) -> pipe.recordInto(spans.get(index).target, cmd));
                    dependency = name;
                }
                graph.sealTopology();
            } catch (RuntimeException | Error error) {
                close();
                throw error;
            }
        }

        boolean matches(PresentationTarget main) {
            if (slots.length != usedSpans || graph.width() != main.width() || graph.height() != main.height()) return false;
            for (int i = 0; i < usedSpans; i++) {
                var pass = spans.get(i);
                if (pass.slot != slots[i] || !pass.name.equals(stages[i]) || pass.access() != accesses[i]) return false;
            }
            return true;
        }

        void execute(PresentationTarget main) {
            for (int i = 0; i < usedSpans; i++) {
                var target = spans.get(i).target;
                if (target != bindings[i]) {
                    graph.importPresentationTarget(slots[i].name(), target);
                    bindings[i] = target;
                }
            }
            graph.execute(device, main);
            counts.indirectPasses += draws;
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

    private final ArrayList<IndirectWork> culling = new ArrayList<>(8);
    private final IndirectWork.Clip clip = new IndirectWork.Clip();
    private boolean clearsAttachments;

    private int storageBindings;

    /** Indexed SSBO slots used by graphics commands, including frames with no compute work. */
    public void useStorageBinding(int slot) { storageBindings = Math.max(storageBindings, slot); }

    public void withCulling(IndirectWork state) { culling.add(state); }

    private int prepareCulling() {
        clip.reset();
        int bindings = storageBindings;
        for (int i = 0; i < culling.size(); i++) {
            bindings = Math.max(bindings, culling.get(i).prepare(clip));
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
        // Consecutive external draws often have no Host geometry between them.
        // A closed, empty batch can still own a block slot that needs recycling.
        if (usedBlocks == 0 && work.isEmpty()) return;
        endBatch();
        if (shared) bindShared();
        if (work.isEmpty()) { reset(); return; }
        Target confirmed = frames.submitting();
        boolean success = false;
        try {
            var main = leases.borrow(confirmed, Slot.MAIN);
            int checked = 1 << Slot.MAIN.ordinal();
            for (int i = 0; i < usedSpans; i++) {
                var p = spans.get(i);
                int bit = 1 << p.slot.ordinal();
                var active = (checked & bit) == 0 ? leases.borrow(targets, p.slot) : leases.current(p.slot);
                if (p.target != active) throw new IllegalStateException("Stale " + p.slot);
                checked |= bit;
            }
            int bindings = prepareCulling();
            state.save(units, clearsAttachments, clearsAttachments, effects, bindings != 0);
            try (var boundary = bindings == 0 ? null : HostGlState.captureIndirectDrawBindings(1, bindings)) {
                stream.upload();
                if (models!=null) models.upload(stream);
                if (particles!=null) particles.upload(stream);
                if (weather!=null) weather.upload(stream);
                device.invalidateState();
                plan(main).execute(main);
                for (int i = 0; i < culling.size(); i++) culling.get(i).submitted();
                counts.submitted++;
                counts.trace.submit(spans.getFirst().name, spans.get(usedSpans-1).name, usedSpans, work.size());
            } finally {
                state.restore(units);
                device.invalidateState();
            }
            success = true;
        } finally {
            reset();
            frames.completed(success);
        }
    }

    private void reset() {
        runs.clear();
        culling.clear();
        storageBindings = 0;
        clearsAttachments = false;
        current = null;
        work.clear();
        for (int i = 0; i < usedSpans; i++) spans.get(i).indirect = null;
        usedSpans = usedBlocks = units = effects = 0;
        stream.clear();
        if (models!=null) models.clear();
        if (particles!=null) particles.clear();
        if (weather!=null) weather.clear();
    }

    @Override public void close() {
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
    }
}

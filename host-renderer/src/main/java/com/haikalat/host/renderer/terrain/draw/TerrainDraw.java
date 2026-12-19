package com.haikalat.host.renderer.terrain.draw;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.graph.pipeline.Recorder;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import org.joml.Vector3f;
import com.haikalat.host.renderer.resource.texture.TerrainSamplers;
import com.haikalat.host.renderer.terrain.batch.TerrainBatch;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;
import com.kaleblangley.haikalat.render3d.geometry.GpuIndexedDrawCuller;
import static org.lwjgl.opengl.GL46C.*;

public final class TerrainDraw implements AutoCloseable {
    private final LayerPass[] passes = new LayerPass[Layer.COUNT];
    private final Counters counters;
    private final TerrainSamplers samplers = new TerrainSamplers();
    private final boolean compute, faces;
    private GpuIndexedDrawCuller culler;

    public TerrainDraw(Counters counters, boolean compute, boolean faces) {
        this.counters = counters;
        this.compute = compute;
        this.faces = faces;
    }

    public void draw(WorldGraph graph, Slot target, Layer layer, FrameInput f, VisibleSections visible, Fog fog) {
        if (visible.layer(layer).isEmpty()) return;
        int index = layer.ordinal();
        if (compute && culler == null) culler = new GpuIndexedDrawCuller(1);
        var pass = passes[index];
        if (pass == null) passes[index] = pass = new LayerPass(graph,layer);
        pass.prepare(target,f,visible,fog);
    }

    /** Reused by one world and layer. Keep scalar bindings and immutable fog, never the borrowed frame. */
    private final class LayerPass implements Recorder.Indirect {
        private final WorldGraph graph;
        private final Layer layer;
        private final TerrainBatch batch;
        private final boolean blend;
        private Vector3f offset;
        private Fog fog;
        private int atlas, light;
        private boolean mipmaps;

        LayerPass(WorldGraph graph, Layer layer) {
            this.graph = graph;
            this.layer = layer;
            batch = new TerrainBatch(layer,compute,faces);
            blend = layer == Layer.TRANSLUCENT || layer == Layer.TRIPWIRE;
        }

        void prepare(Slot target, FrameInput frame, VisibleSections visible, Fog fog) {
            this.fog = fog;
            atlas = graph.texture(frame.blockAtlas());
            light = graph.texture(frame.lightmap());
            mipmaps = frame.mipmaps();
            offset = batch.prepare(frame,visible,counters);
            if (compute || faces) batch.prepareCull(graph,frame);
            if (batch.positionTails()) graph.useStorageBinding(1);
            graph.record(target,2,this);
        }

        @Override public int effects() {
            return GEOMETRY | INDIRECT_BUFFER | (blend ? BLEND_PARAMETERS : 0);
        }

        @Override public boolean needsUpdate() { return batch.needsUpdate(); }

        @Override public void update(CommandBuffer cmd) {
            batch.cull(graph,cmd,culler,counters);
        }

        @Override public void record(CommandBuffer cmd) {
            var program = graph.programs().get(batch.positionTails() ? "terrain/compact" : "terrain/terrain");
            cmd.bindShader(program).enableDepthTest(true).depthFunc(GL_LEQUAL).depthMask(true)
                    .enableCullFace(true).enableBlend(blend);
            if (blend) cmd.blendFuncSeparate(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA,GL_ONE,GL_ONE_MINUS_SRC_ALPHA);
            graph.uniforms(cmd,program,fog);
            cmd.setUniformVec3(program,"Eye",offset)
                    .setUniformVec3(program,"OriginShift",batch.originShift())
                    .setUniformInt(program,"Layer",layer.ordinal())
                    .bindTexture(0,atlas).bindTexture(1,light);
            samplers.begin(cmd,layer,mipmaps);
            batch.draw(cmd,counters);
            samplers.end(cmd);
        }
    }

    @Override public void close() {
        samplers.close();
        for (var pass : passes) if (pass != null) pass.batch.close();
        if (culler != null) culler.close();
    }
}

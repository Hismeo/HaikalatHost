package com.haikalat.host.renderer.graph;

import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.api.interop.Targets;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.graph.pipeline.Recorder;
import com.haikalat.host.renderer.runtime.FrameCoordinator;
import com.haikalat.host.renderer.resource.material.Style;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.backend.shader.ShaderProgram;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.rendering.geometry.IndexedDraw;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import static org.lwjgl.opengl.GL46C.*;

/** The only visibility between the compute write and the real MDI fetch comes from the graph. */
public final class IndirectGraphTest {
    private static final String COMPUTE = """
        #version 450 core
        layout(local_size_x=1) in;
        layout(std430,binding=1) writeonly buffer Indirect { uint commands[]; };
        uniform int Count;
        void main() {
            commands[0]=uint(Count); commands[1]=1u;
            commands[2]=0u; commands[3]=0u; commands[4]=0u;
        }
        """;
    private static final String VERTEX = """
        #version 450 core
        void main() {
            vec2 p = vec2((gl_VertexID<<1)&2,gl_VertexID&2);
            gl_Position=vec4(p*2.0-1.0,0,1);
        }
        """;
    private static final String FRAGMENT = """
        #version 450 core
        out vec4 pixel;
        void main() { pixel=vec4(1); }
        """;

    public static void run() {
        var counters = new Counters();
        var frames = new FrameCoordinator();
        var options = new RenderOptions(new RenderOptions.Terrain(1,false,false,false),false,RenderOptions.Stream.ORPHAN,false,0);
        var view = new FrameInput(0,0,0,0,0,64,4,0,1,true,new Matrix4f(),new Matrix4f(),new Quaternionf(),
                0,0,false,false);
        int vao=glCreateVertexArrays(), indices=glCreateBuffers(), previous=glCreateBuffers();
        int fbo=glCreateFramebuffers(), color=glCreateTextures(GL_TEXTURE_2D);
        int query=glGenQueries();
        try (var graph = new WorldGraph(frames,counters,options);
             var compute=ShaderProgram.fromComputeSource(COMPUTE);
             var paint=ShaderProgram.fromSources(VERTEX,FRAGMENT);
             var table=new GlBuffer(GL_DRAW_INDIRECT_BUFFER,GL_DYNAMIC_DRAW)) {
            glTextureStorage2D(color,1,GL_RGBA8,1,1);
            glNamedFramebufferTexture(fbo,GL_COLOR_ATTACHMENT0,color,0);
            glNamedBufferData(indices,new int[]{0,1,2},GL_STATIC_DRAW);
            glVertexArrayElementBuffer(vao,indices);
            glNamedBufferData(previous,128,GL_DYNAMIC_DRAW);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,previous);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,previous);
            table.allocateDynamicStorage(20);
            var targets = new Targets() {
                Target target;
                @Override public Target find(Slot slot) { return slot==Slot.MAIN ? target : null; }
                @Override public boolean separateTransparency() { return false; }
                @Override public boolean outlines() { return false; }
            };
            int[] pixel = new int[1];
            for (int i=0; i<8; i++) {
                int step=i;
                boolean update=(step&1)==0;
                boolean visible=(step&2)==0;
                targets.target=new Target(fbo,color,0,1,1,i+1);
                if (!frames.begin(targets)) throw new AssertionError("Missing test target");
                graph.begin(view, targets, (int) (frames.frame() & 1));
                try {
                    graph.stage("SOLID");
                    graph.clear(Slot.MAIN,0,0,0,0);
                    if (update) graph.useStorageBinding(1);
                    graph.record(Slot.MAIN,0,new Recorder.Indirect() {
                        @Override public boolean needsUpdate() { return update; }
                        @Override public void update(CommandBuffer cmd) {
                            if (!update) throw new AssertionError("Repeated compute producer");
                            cmd.bindShader(compute).bindStorageBuffer(1,table,0,20)
                                    .setUniformInt(compute,"Count",visible ? 3 : 0).dispatchCompute(1,1,1);
                        }
                        @Override public void record(CommandBuffer cmd) {
                            rejectReentry(() -> graph.stage("STALE"));
                            rejectReentry(graph::submit);
                            rejectReentry(graph::end);
                            rejectReentry(graph.geometry()::consumed);
                            rejectReentry(graph.geometry()::reset);
                            cmd.bindShader(paint).enableCullFace(false).enableDepthTest(false)
                                    .bindVertexArray(vao).multiDrawIndexedIndirect(IndexedDraw.Topology.TRIANGLES,
                                            IndexedDraw.IndexType.UINT32,table,0L,1,20);
                        }
                    });
                    glBeginQuery(GL_TIME_ELAPSED,query);
                    graph.submit();
                    requireFrameQuery(query,"indirect");
                    glEndQuery(GL_TIME_ELAPSED);
                } finally {
                    graph.end();
                    frames.end();
                }
                glGetTextureImage(color,0,GL_RGBA,GL_UNSIGNED_BYTE,pixel);
                if (pixel[0]!=(visible ? -1 : 0)) throw new AssertionError("Stale GPU command at step "+step);
                if (glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,1)!=previous
                        || glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING)!=previous || glGetError()!=GL_NO_ERROR)
                    throw new AssertionError("Leaked external bindings");
            }
            if (counters.worldPlans!=2 || counters.indirectPasses!=8 || counters.indirectUpdates!=4
                    || counters.submitted!=8) throw new AssertionError("Unexpected graph plan or submission count");
            checkFrameQuery(graph,frames,view,query);
        } finally {
            if (glGetQueryi(GL_TIME_ELAPSED,GL_CURRENT_QUERY)==query) glEndQuery(GL_TIME_ELAPSED);
            glDeleteQueries(query);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,0);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,0);
            frames.close();
            glDeleteFramebuffers(fbo);
            glDeleteTextures(color);
            glDeleteVertexArrays(vao);
            glDeleteBuffers(indices);
            glDeleteBuffers(previous);
        }
        System.out.println("PASS graph-owned compute to MDI transition, sealed pages, cached draws and target rebinding");
    }

    /** The client may own GL_TIME_ELAPSED from before the world clear through the final blit. */
    private static void checkFrameQuery(WorldGraph graph, FrameCoordinator frames, FrameInput view, int query) {
        var slots=Slot.values();
        var surfaces=new Target[slots.length];
        var targets=new Targets() {
            @Override public Target find(Slot slot) { return surfaces[slot.ordinal()]; }
            @Override public boolean separateTransparency() { return true; }
            @Override public boolean outlines() { return true; }
        };
        try {
            for (var slot:slots) {
                int fbo=glCreateFramebuffers(), color=glCreateTextures(GL_TEXTURE_2D), depth=glCreateTextures(GL_TEXTURE_2D);
                surfaces[slot.ordinal()]=new Target(fbo,color,depth,1,1,1);
                glTextureStorage2D(color,1,GL_RGBA8,1,1);
                glTextureStorage2D(depth,1,GL_DEPTH_COMPONENT24,1,1);
                glNamedFramebufferTexture(fbo,GL_COLOR_ATTACHMENT0,color,0);
                glNamedFramebufferTexture(fbo,GL_DEPTH_ATTACHMENT,depth,0);
            }
            checkOutlines(frames,view,targets);
            // Exercise both a new plan and its cached playback.
            for (int i=0;i<2;i++) {
                glBeginQuery(GL_TIME_ELAPSED,query);
                requireFrameQuery(query,"begin");
                if (!frames.begin(targets)) throw new AssertionError("Missing composite target");
                graph.begin(view,targets,i);
                try {
                    for (var slot:slots) graph.clear(slot,0,0,0,0);
                    graph.submit();
                    requireFrameQuery(query,"world");
                    graph.composite(true);
                    requireFrameQuery(query,"outline");
                    graph.composite(false);
                    requireFrameQuery(query,"transparency");
                } finally {
                    graph.end();
                    frames.end();
                }
                glEndQuery(GL_TIME_ELAPSED);
                requireFrameQuery(0,"end");
            }
        } finally {
            for (var t:surfaces) if (t!=null) {
                glDeleteFramebuffers(t.framebuffer());
                glDeleteTextures(t.color());
                glDeleteTextures(t.depth());
            }
        }
        System.out.println("PASS client frame query across world, outline and transparency graphs");
    }

    /** Overlapping quads expose both changed order and incorrect indirection after mask batching. */
    private static void checkOutlines(FrameCoordinator frames, FrameInput view, Targets targets) {
        var counters = new Counters(1);
        var options = new RenderOptions(new RenderOptions.Terrain(1,false,false,false),true,
                RenderOptions.Stream.ORPHAN,true,0);
        var quad = new Geometry(new float[]{0,1,0, -1,-1,0,0,0, 1,-1,0,1,0, 1,1,0,1,1, -1,1,0,0,1});
        var pose = new Matrix4f();
        try (var graph = new WorldGraph(frames,counters,options)) {
            if (!frames.begin(targets)) throw new AssertionError("Missing outline targets");
            graph.begin(view,targets,0);
            try {
                graph.stage("ENTITIES");
                graph.clear(Slot.MAIN,0,0,0,0);
                graph.clear(Slot.OUTLINE,0,0,0,0);
                graph.beginShared();
                var geometry = graph.geometry();
                for (int i = 0; i < 32; i++) {
                    geometry.batch(Slot.MAIN,Style.MODEL,0,Fog.NONE);
                    if (!geometry.model(quad,null,pose,null,i == 31 ? 0xff0000ff : -1,0,false))
                        throw new AssertionError("No model geometry");
                    geometry.batch(Slot.OUTLINE,Style.OUTLINE,0,Fog.NONE);
                    if (!geometry.model(quad,null,pose,null,i == 31 ? 0xff00ff00 : -1,0,false))
                        throw new AssertionError("No mask geometry");
                }
                graph.endShared();
                graph.submit();
                if (!counters.trace.report().contains("passes=2 records=2") || counters.modelGroups != 2)
                    throw new AssertionError(counters.trace.report());
                int[] pixel = new int[1];
                glGetTextureImage(targets.require(Slot.MAIN).color(),0,GL_RGBA,GL_UNSIGNED_BYTE,pixel);
                if (pixel[0] != 0xff0000ff) throw new AssertionError("Main order: "+Integer.toHexString(pixel[0]));
                glGetTextureImage(targets.require(Slot.OUTLINE).color(),0,GL_RGBA,GL_UNSIGNED_BYTE,pixel);
                if (pixel[0] != 0xff00ff00) throw new AssertionError("Mask order: "+Integer.toHexString(pixel[0]));
            } finally {
                graph.end();
                frames.end();
            }
        }
        System.out.println("PASS 32 interleaved rigid bodies and masks, 2 passes, stable color order");
    }

    private static void requireFrameQuery(int expected,String stage) {
        int active=glGetQueryi(GL_TIME_ELAPSED,GL_CURRENT_QUERY);
        int error=glGetError();
        if (active!=expected || error!=GL_NO_ERROR)
            throw new AssertionError(stage+" expected frame query "+expected+", active="+active+", GL error="+error);
    }

    private static void rejectReentry(Runnable action) {
        try {
            action.run();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("A recording callback modified the current submission");
    }
}

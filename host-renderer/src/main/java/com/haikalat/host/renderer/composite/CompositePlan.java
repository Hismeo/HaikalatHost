package com.haikalat.host.renderer.composite;

import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.api.interop.Targets;
import com.haikalat.host.renderer.resource.material.Programs;
import com.kaleblangley.haikalat.backend.RenderFormat;
import com.kaleblangley.haikalat.backend.texture.Sampler;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.device.GlRenderDevice;
import com.kaleblangley.haikalat.core.graph.RenderGraph;
import com.kaleblangley.haikalat.core.presentation.ExternalAttachment;
import com.kaleblangley.haikalat.core.presentation.PresentationTarget;
import static org.lwjgl.opengl.GL46C.*;

/** Host-defined post chains. Temporary colors belong to the graph, never to the borrowed framebuffer. */
public final class CompositePlan implements AutoCloseable {
    private static final Slot[] SOURCES={Slot.MAIN,Slot.TRANSLUCENT,Slot.ITEMS,Slot.PARTICLES,Slot.WEATHER,Slot.CLOUDS};
    private final Slot[] inputs;
    private final Target[] active;
    private final Programs programs;
    private final int vao;
    private final boolean outline;
    private RenderGraph graph;
    private PresentationTarget output;
    private Sampler linear;

    public CompositePlan(boolean outline,Programs programs,int vao) {
        this.outline=outline;
        this.programs=programs;
        this.vao=vao;
        inputs=outline ? new Slot[]{Slot.OUTLINE} : SOURCES;
        active=new Target[inputs.length];
    }

    private void configure(Targets targets) {
        if (graph!=null) graph.close();
        if (outline && linear==null) linear=Sampler.linearClampToEdge();
        var dest=targets.require(inputs[0]);
        int width=dest.width(), height=dest.height();
        output=PresentationTarget.borrowed(dest.framebuffer(),null,null,width,height,dest.generation());
        graph=RenderGraph.withoutGpuTiming(width,height);
        graph.importPresentationTarget("output",output);
        var pass=graph.addPass(outline?"edge":"sort_layers").createColor("composed",GL_RGBA8).noClear();
        for (int i=0; i<inputs.length; i++) {
            Target t=active[i]=targets.require(inputs[i]);
            String color=inputs[i].name()+"_color";
            if (t.width()!=width || t.height()!=height) throw new IllegalStateException("Mismatched attachment "+color);
            int format=glGetTextureLevelParameteri(t.color(),0,GL_TEXTURE_INTERNAL_FORMAT);
            RenderFormat nativeFormat=switch(format) {
                case GL_RGBA8, GL_RGBA -> RenderFormat.RGBA8;
                case GL_RGBA16F -> RenderFormat.RGBA16F;
                case GL_RGBA32F -> RenderFormat.RGBA32F;
                case GL_SRGB8_ALPHA8 -> RenderFormat.SRGB8_ALPHA8;
                default -> throw new IllegalArgumentException("Unsupported color attachment "+format);
            };
            graph.importExternalColor(color,ExternalAttachment.borrowedColor(t.color(),nativeFormat,width,height));
            pass.readsColorAttachment(color);
            if (!outline) {
                if (t.depth()<=0) throw new IllegalStateException("Missing depth "+inputs[i]);
                String depth=inputs[i].name()+"_depth";
                int type=glGetTextureLevelParameteri(t.depth(),0,GL_TEXTURE_INTERNAL_FORMAT);
                if (type==GL_DEPTH24_STENCIL8) graph.importExternalDepth(depth,
                        ExternalAttachment.borrowedDepthStencil(t.depth(),width,height));
                else if (type==GL_DEPTH_COMPONENT24 || type==GL_DEPTH_COMPONENT &&
                        glGetTextureLevelParameteri(t.depth(),0,GL_TEXTURE_DEPTH_SIZE)==24)
                    graph.importExternalDepth(depth,ExternalAttachment.borrowedDepth(t.depth(),RenderFormat.DEPTH_COMPONENT24,width,height));
                // A depth32f+stencil host surface has no RenderFormat in Core 0.29.2. Keep an explicit
                // external sample dependency and bind the actual texture without declaring a false format.
                pass.samplesStorageImage(depth);
            }
        }
        pass.execute((resources,cmd) -> {
            raster(cmd,outline?"outline":"transparent");
            if (outline) cmd.bindTexture(0,active[0].color());
            else for (int i=0; i<active.length; i++) {
                cmd.bindTexture(2*i,active[i].color()).bindTexture(2*i+1,active[i].depth());
            }
            cmd.drawArrays(GL_TRIANGLES,0,3);
        });
        if (outline) {
            graph.addPass("horizontal").dependsOn("edge").readsColorAttachment("composed").createColor("soft",GL_RGBA8).noClear()
                    .execute((resources,cmd) -> blur(cmd,resources.colorAttachment("composed"),1));
            graph.addPass("vertical").dependsOn("horizontal").readsColorAttachment("soft").writeToPresentationTarget("output").noClear()
                    .execute((resources,cmd) -> {
                        clearOutputDepth(cmd);
                        blur(cmd,resources.colorAttachment("soft"),0);
                    });
        } else {
            graph.addPass("copy_color").dependsOn("sort_layers").readsColorAttachment("composed").writeToPresentationTarget("output").noClear()
                    .execute((resources,cmd) -> {
                        // The original depth is an input of sort_layers and must survive until this pass.
                        clearOutputDepth(cmd);
                        cmd.blitColorToPresentation(resources.framebufferOfPass("sort_layers"),output);
                    });
        }
        graph.sealTopology();
    }

    private void clearOutputDepth(CommandBuffer cmd) {
        // The game's final full-screen pass clears the output before replacing its
        // color. Later debug geometry and AFTER_LEVEL must see that cleared depth.
        if (active[0].depth() > 0) cmd.depthMask(true).clear(false,true);
    }

    private void raster(CommandBuffer cmd,String shader) {
        cmd.bindVertexArray(vao).bindShader(programs.get("composite/"+shader))
                .enableDepthTest(false).depthMask(false).enableBlend(false).enableCullFace(false);
    }
    private void blur(CommandBuffer cmd,int source,int horizontal) {
        raster(cmd,"blur");
        cmd.setUniformInt(programs.get("composite/blur"),"Horizontal",horizontal)
                .bindTexture(0,source).bindSampler(0,linear).drawArrays(GL_TRIANGLES,0,3).bindSampler(0,null);
    }

    public void execute(Targets targets,GlRenderDevice device) {
        boolean dirty=graph==null;
        for (int i=0; !dirty && i<inputs.length; i++) dirty=!targets.require(inputs[i]).equals(active[i]);
        if (dirty) {
            try { configure(targets); }
            catch (RuntimeException | Error failure) { close(); throw failure; }
        }
        graph.execute(device,output);
    }

    @Override public void close() {
        if (graph!=null) graph.close();
        if (linear!=null) linear.close();
        linear=null;
        graph=null;
        output=null;
    }
}

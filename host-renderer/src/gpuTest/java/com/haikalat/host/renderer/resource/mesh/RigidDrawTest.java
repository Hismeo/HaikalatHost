package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.resource.material.Programs;
import com.kaleblangley.haikalat.core.device.GlRenderDevice;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import static org.lwjgl.opengl.GL46C.*;

/** Real GL 4.6 rendering of per-instance colors, growth, binding offsets and slot reuse. */
public final class RigidDrawTest {
    private static final float[] QUAD = {0,1,0,
            -.22f,-.22f,0,0,0, .22f,-.22f,0,1,0,
            .22f,.22f,0,1,1, -.22f,.22f,0,0,1};

    public static void run(Programs programs) {
        checkIndices();
        var device=new GlRenderDevice();
        var cmd=device.createCommandBuffer();
        var shader=programs.get("entity/rigid");
        var shape=new Geometry(QUAD);
        for (var mode : RenderOptions.Stream.values()) {
            var counts=new Counters();
            var options = new RenderOptions(new RenderOptions.Terrain(1, false, false, false), true, mode, false, 0);
            try (var stream=new StreamBuffer(); var meshes=new RigidMeshes(counts);
                 var geometry = new GeometryBuffer(options, counts)) {
                glViewport(0,0,64,64);
                glDisable(GL_DITHER);
                glDisable(GL_CULL_FACE);
                glDisable(GL_DEPTH_TEST);
                glDisable(GL_BLEND);
                glClearColor(0,0,0,1);
                for (int frame=0;frame<5;frame++) {
                    stream.begin(counts,mode);
                    geometry.begin(frame & 1);
                    meshes.using(geometry);
                    try {
                        for (int batch=0;batch<2;batch++) {
                            glClear(GL_COLOR_BUFFER_BIT);
                            geometry.batch(Slot.MAIN, Style.MODEL, 0, Fog.NONE);
                            int extras=frame==1 && batch==0 ? 1200 : 1;
                            var offscreen=new Matrix4f().translation(5,5,0);
                            for (int i=0;i<extras;i++) {
                                Geometry part=extras==1 ? shape : new Geometry(QUAD.clone());
                                if (!geometry.model(part,null,offscreen,offscreen,-1,0,false)) throw new AssertionError("Rejected quad");
                            }
                            boolean swap=(frame+batch)%2==1;
                            geometry.model(shape,null,new Matrix4f().translation(-.5f,0,0),new Matrix4f(),swap?0xff00ff00:0xff0000ff,0,false);
                            geometry.model(shape,null,new Matrix4f().translation(.5f,0,0),new Matrix4f(),swap?0xff0000ff:0xff00ff00,0,false);
                            if (geometry.seal() != 1 || geometry.run(0).length() != extras + 2)
                                throw new AssertionError("Lost a CPU model range");
                            meshes.order(0,extras);
                            meshes.order(extras+1,1);
                            meshes.order(extras,1);
                            meshes.upload(stream);
                            device.invalidateState();
                            cmd.bindVertexArray(meshes.vao()).bindShader(shader)
                                    .setUniformMat4(shader,"Projection",new Matrix4f())
                                    .setUniformMat4(shader,"View",new Matrix4f())
                                    .setUniformVec2(shader,"FogRange",10,20)
                                    .setUniformInt(shader,"Lit",0)
                                    .setUniformInt(shader,"Textured",0);
                            meshes.record(cmd,extras,2);
                            device.execute(cmd);
                            cmd.reset();
                            checkColor(16,swap);
                            checkColor(48,!swap);
                            meshes.clear();
                            geometry.consumed();
                            geometry.reset();
                        }
                    } finally { geometry.end(); stream.end(); }
                }
                if (counts.modelUploads!=1201 || counts.modelGroups!=10) throw new AssertionError(counts.summary());
            }
            if (mode != RenderOptions.Stream.ORPHAN && (counts.stream.issued!=5 || counts.stream.completed!=5 || counts.stream.writes!=10))
                throw new AssertionError(counts.summary());
        }
        glBindVertexArray(0);
        glUseProgram(0);
        System.out.println("PASS rigid models, 20 batches, 2 arena growth runs, ordered draws and 5 slot fences");
    }

    private static void checkColor(int x,boolean green) {
        try (var stack=MemoryStack.stackPush()) {
            var rgba=stack.malloc(4);
            glReadPixels(x,32,1,1,GL_RGBA,GL_UNSIGNED_BYTE,rgba);
            int error=glGetError();
            int r=rgba.get(0)&255,g=rgba.get(1)&255,b=rgba.get(2)&255;
            if (error!=GL_NO_ERROR || r!=(green?0:255) || g!=(green?255:0) || b!=0)
                throw new AssertionError("x="+x+" green="+green+" rgb="+r+","+g+","+b+" GL error="+error);
        }
    }

    private static void checkIndices() {
        var data=MemoryUtil.memAllocInt(201);
        try {
            data.put(0x12345678);
            QuadIndices.write(data,11,198);
            if (data.position()!=199 || data.get(0)!=0x12345678) throw new AssertionError("Wrong quad offset");
            int[] lane={0,1,2,2,3,0};
            for(int i=0;i<198;i++) if (data.get(i+1)!=11+i/6*4+lane[i%6]) throw new AssertionError("Index "+i);
            try {
                QuadIndices.write(data,0,6);
                throw new AssertionError("Allowed out-of-range indices");
            } catch (IllegalArgumentException expected) { }
        } finally { MemoryUtil.memFree(data); }
    }

    private RigidDrawTest() {}
}

package com.haikalat.host.renderer.sky.cloud;

import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.SkyState;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.resource.mesh.StreamBuffer;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import static org.lwjgl.opengl.GL46C.*;

/** The cloud texture scrolls over a reusable grid. Only the flat/volumetric option changes the mesh. */
public final class CloudRenderer implements AutoCloseable {
    private StreamBuffer mesh;
    private int indices;
    private static final int FLAT = 0, BOTTOM = 1, TOP = 2;
    private static final float INSET = 1f/1024;
    private int shell = -1;
    private final Matrix4f transform = new Matrix4f();
    private final Vector4f tint = new Vector4f();

    public void render(WorldGraph g, FrameInput frame, SkyState s, Fog fog, boolean separate) {
        if (Float.isNaN(s.cloudHeight()) || s.cloudTexture() <= 0 || s.cloudQuality() == SkyState.CloudQuality.OFF) return;
        boolean volume = s.cloudQuality() == SkyState.CloudQuality.FANCY;
        double x = (frame.x() + frame.time() * 0.03f) / 12, z = frame.z() / 12 + 0.33f;
        float y = s.cloudHeight() - (float)frame.y() + 0.33f;
        float base = (float)Math.floor(y/4) * 4;
        int faces = volume ? (base > -5 ? BOTTOM : 0) | (base <= 5 ? TOP : 0) : FLAT;
        if (faces != shell) build(faces);
        transform.set(g.view()).scale(12,1,12)
                .translate(-(float)(x-Math.floor(x)), y-base, -(float)(z-Math.floor(z)));
        tint.set(s.clouds(), 0.8f);
        float u = (Math.floorMod((int)Math.floor(x), 2048)) / 256f;
        float v = (Math.floorMod((int)Math.floor(z), 2048)) / 256f;
        int texture = g.texture(s.cloudTexture());
        g.record(separate ? Slot.CLOUDS : Slot.MAIN, 1, cmd -> {
            var program = g.programs().get("sky/cloud");
            cmd.bindShader(program).bindVertexArray(mesh.vao()).bindTexture(0, texture);
            g.uniforms(cmd, program, fog, transform);
            cmd.setUniformVec2(program, "Scroll", u, v).setUniformVec4(program, "CloudColor", tint)
                    .setUniformFloat(program, "BaseHeight", base)
                    .enableDepthTest(true).depthMask(true).depthFunc(GL_LEQUAL)
                    .enableCullFace(false).enableBlend(true);
            if (volume) {
                // Depth-only prepass expressed using a color-preserving blend.
                cmd.blendFunc(GL_ZERO, GL_ONE).drawElements(GL_TRIANGLES, indices, GL_UNSIGNED_INT);
            }
            cmd.blendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
                    .drawElements(GL_TRIANGLES, indices, GL_UNSIGNED_INT);
        });
    }

    private void build(int faces) {
        if (mesh == null) mesh = new StreamBuffer();
        shell = faces;
        if (faces == FLAT) {
            for (int x = -32; x < 32; x+=32) {
                for (int z = -32; z < 32; z+=32) face(x,z,32,0,3);
            }
        } else {
            for (int x = -24; x <= 32; x+=8) {
                for (int z = -24; z <= 32; z+=8) {
                    if ((faces & BOTTOM) != 0) face(x,z,8,0,0);
                    if ((faces & TOP) != 0) face(x,z,8,4-INSET,3);
                    if (x >= 0) walls(x,z,true,0);
                    if (x <= 8) walls(x,z,true,1-INSET);
                    if (z >= 0) walls(z,x,false,0);
                    if (z <= 8) walls(z,x,false,1-INSET);
                }
            }
        }
        indices = mesh.size() / 4 * 6;
        mesh.upload();
        mesh.clear();
    }

    private void face(int x, int z, int step, float y, int shade) {
        for (int j=0; j<4; j++) {
            int px=x+((j==1 || j==2)?step:0), pz=z+(j<2?step:0);
            mesh.vertex(px,y,pz,-1,px/256f,pz/256f,shade);
        }
    }

    private void walls(int start, int along, boolean fixedX, float inset) {
        for (int cell=start; cell<start+8; cell++) {
            float p=cell+inset, center=(cell+.5f)/256;
            for (int i=0; i<4; i++) {
                boolean middle = i==1 || i==2;
                float edge=along+((fixedX ? i<2 : middle)?8:0);
                float y=(fixedX ? middle : i<2)?4:0;
                if (fixedX) mesh.vertex(p,y,edge,-1,center,edge/256,2);
                else mesh.vertex(edge,y,p,-1,edge/256,center,1);
            }
        }
    }

    @Override public void close() { if (mesh != null) mesh.close(); }
}

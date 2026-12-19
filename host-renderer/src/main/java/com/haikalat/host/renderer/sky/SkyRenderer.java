package com.haikalat.host.renderer.sky;

import com.haikalat.host.renderer.scene.GameAngles;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.SkyState;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.resource.mesh.StreamBuffer;
import com.haikalat.host.renderer.scene.Color;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import java.util.Random;
import static com.haikalat.host.renderer.api.interop.Target.Slot.MAIN;
import static org.lwjgl.opengl.GL46C.*;

/** Sky geometry uses the same projection as terrain, without camera translation. */
public final class SkyRenderer implements AutoCloseable {
    private final Matrix4f orbit = new Matrix4f();
    private final Quaternionf rotation = new Quaternionf();
    private final Vector3f scratch = new Vector3f();
    private final Vector4f brightness = new Vector4f();
    private static final int FAN = 10;
    private final Vector4f day = new Vector4f(), night = new Vector4f(0,0,0,1);
    private final Matrix4f lowerView = new Matrix4f();
    private StreamBuffer discs, stars;
    private int starIndices;

    public void render(WorldGraph g, SkyState s, Fog fog) {
        if (s.hideSky() || s.foggy() || s.medium() == SkyState.Medium.LAVA || s.medium() == SkyState.Medium.POWDER_SNOW) return;
        if (s.kind() == SkyState.Kind.END) {
            cube(g, s.endSky());
            return;
        }
        if (s.kind() != SkyState.Kind.NORMAL) return;
        if (discs == null) buildDiscs();
        day.set(s.sky(),1);
        disc(g, false, fog);
        if (s.sunrise() != null) sunrise(g, s.sunrise(), s.sunAngle());
        // Celestial quads are generated in eye space. Preserve the day fraction → degrees → radians order.
        orbit.set(g.view()).rotate(rotation.rotationY(-(float)Math.PI/2))
                .rotate(rotation.rotationX(s.timeOfDay()*360f*(float)(Math.PI/180)));
        float clear = 1 - s.rain();
        int white = -1;
        g.geometry().batch(MAIN, Style.CELESTIAL, s.sun(), Fog.NONE, clear);
        corner(g,-30,100,-30,white,0,0);
        corner(g,30,100,-30,white,1,0);
        corner(g,30,100,30,white,1,1);
        corner(g,-30,100,30,white,0,1);
        float u = (s.moonPhase() & 3) * 0.25f, v = (s.moonPhase() >> 2 & 1) * 0.5f;
        g.geometry().batch(MAIN, Style.CELESTIAL, s.moon(), Fog.NONE, clear);
        corner(g,-20,-100,20,white,u + 0.25f,v + 0.5f);
        corner(g,20,-100,20,white,u,v + 0.5f);
        corner(g,20,-100,-20,white,u,v);
        corner(g,-20,-100,-20,white,u + 0.25f,v);
        float intensity = s.stars() * clear;
        if (intensity > 0) {
            if (stars == null) buildStars();
            brightness.set(intensity);
            g.record(MAIN, 0, cmd -> {
                var program = g.programs().get("sky/stars");
                Style.CELESTIAL.raster(cmd);
                cmd.bindShader(program).bindVertexArray(stars.vao());
                g.uniforms(cmd, program, Fog.NONE, orbit);
                cmd.setUniformVec4(program, "Brightness", brightness)
                        .drawElements(GL_TRIANGLES, starIndices, GL_UNSIGNED_INT);
            });
        }
        if (s.horizonOffset() < 0) disc(g, true, fog);
    }

    private void buildStars() {
        stars = new StreamBuffer();
        Random random = new Random(10842L);
        Vector3f center = new Vector3f();
        Quaternionf orientation = new Quaternionf();
        for (int i = 0; i < 1500; i++) {
            center.set(random.nextFloat() * 2 - 1, random.nextFloat() * 2 - 1, random.nextFloat() * 2 - 1);
            float radius = 0.15f + random.nextFloat() * 0.1f;
            float length = center.lengthSquared();
            if (length >= 1 || length <= 0.01f) continue;
            center.normalize(100);
            float spin = (float)(random.nextDouble() * (float)Math.PI * 2);
            orientation.rotationTo(0,0,-1,center.x,center.y,center.z).rotateZ(spin);
            // The sampled point is a corner. Walk the four tangent edges in sequence.
            for (int j=0; j<4; j++) {
                scratch.set(j<2 ? radius : -radius, j==0 || j==3 ? -radius : radius,0).rotate(orientation);
                center.add(scratch);
                stars.vertex(center.x,center.y,center.z,-1,0,0,0);
            }
        }
        starIndices = stars.size() / 4 * 6;
        stars.upload();
        stars.clear();
    }

    private void cube(WorldGraph g, int texture) {
        g.geometry().batch(MAIN, Style.END, texture, Fog.NONE);
        int color = Color.rgb(0x282828);
        for (int face = 0; face < 6; face++) {
            orbit.set(g.view());
            float quarter=(float)Math.PI/2;
            if (face==1) orbit.rotate(rotation.rotationX(quarter));
            if (face==2) orbit.rotate(rotation.rotationX(-quarter));
            if (face==3) orbit.rotate(rotation.rotationX((float)Math.PI));
            if (face>=4) orbit.rotate(rotation.rotationZ(face==4 ? quarter : -quarter));
            corner(g,-100,-100,-100,color,0,0);
            corner(g,-100,-100,100,color,0,16);
            corner(g,100,-100,100,color,16,16);
            corner(g,100,-100,-100,color,16,0);
        }
    }

    private void corner(WorldGraph g, float x, float y, float z, int color, float u, float v) {
        orbit.transformPosition(scratch.set(x,y,z));
        g.geometry().vertex(scratch.x, scratch.y, scratch.z, color, u, v, 0);
    }

    private void buildDiscs() {
        discs = new StreamBuffer();
        for (int i=0; i<2; i++) {
            float sign = i==0 ? 1 : -1;
            discs.vertex(0,16*sign,0,-1,0,0,0);
            for (int step=-4; step<=4; step++) {
                float a = step * 45 * (float)(Math.PI/180);
                discs.vertex(sign*512*GameAngles.cos(a),16*sign,512*GameAngles.sin(a),-1,0,0,0);
            }
        }
        discs.upload();
        discs.clear();
    }

    private void disc(WorldGraph graph, boolean lower, Fog fog) {
        graph.record(MAIN,0,cmd -> {
            var program=graph.programs().get(Style.SKY.shader);
            Style.SKY.raster(cmd);
            cmd.bindShader(program).bindVertexArray(discs.vao());
            if (lower) graph.uniforms(cmd,program,fog,lowerView.set(graph.view()).translate(0,12,0));
            else graph.uniforms(cmd,program,fog);
            cmd.setUniformVec4(program,"Horizon",lower ? night : day)
                    .drawArrays(GL_TRIANGLE_FAN, lower ? FAN : 0, FAN);
        });
    }

    private void sunrise(WorldGraph g, Vector4fc c, float angle) {
        g.geometry().batch(MAIN, Style.SKY_FADE, 0, Fog.NONE);
        int center = Color.rgba(c.x(), c.y(), c.z(), c.w()), edge = center & 0xffffff;
        float quarter=(float)Math.PI/2;
        // Applying the camera on the GPU instead changes the fan's alpha at grazing angles.
        orbit.set(g.view()).rotate(rotation.rotationX(quarter));
        orbit.rotate(rotation.rotationZ(GameAngles.sin(angle)<0 ? (float)Math.PI : 0));
        orbit.rotate(rotation.rotationZ(quarter));
        corner(g,0,100,0,center,0,0);
        for (int side = 0; side <= 16; side++) {
            float a = side * (float)(Math.PI * 2) / 16;
            float cos = GameAngles.cos(a), sin = GameAngles.sin(a);
            corner(g,sin*120,cos*120,-cos*40*c.w(),edge,0,0);
        }
    }

    @Override public void close() {
        if (discs!=null) discs.close();
        if (stars!=null) stars.close();
    }
}

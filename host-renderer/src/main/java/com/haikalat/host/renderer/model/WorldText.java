package com.haikalat.host.renderer.model;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.resource.material.Style;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

public final class WorldText {
    private final WorldGraph graph;
    private final GlyphQuads batch=new GlyphQuads();
    private final Vector3f p = new Vector3f();

    public WorldText(WorldGraph graph) { this.graph=graph; }

    private void background(Matrix4fc pose, float x0, float y0, float x1, float y1, int color, Fog fog, boolean seeThrough) {
        graph.batch(Slot.MAIN,seeThrough ? Style.XRAY : Style.TEXT_BACKGROUND,0,fog);
        float z=.01f;
        vertex(pose,x0,y0,z,color,0,0,0);
        vertex(pose,x0,y1,z,color,0,0,0);
        vertex(pose,x1,y1,z,color,0,0,0);
        vertex(pose,x1,y0,z,color,0,0,0);
    }

    public void draw(Matrix4fc pose, GlyphRun line, float x, float y, int light, float alpha, Fog fog, boolean seeThrough) {
        draw(pose,line,x,y,light,alpha,fog,seeThrough ? Style.TEXT_XRAY : Style.TEXT,
                seeThrough ? Style.GLYPH_XRAY : Style.GLYPH,0);
    }

    public void sign(Matrix4fc pose, GlyphRun line, float x, float y, int light, Fog fog) {
        draw(pose,line,x,y,light,1,fog,Style.SIGN_TEXT,Style.SIGN_GLYPH,0);
    }

    public void name(Matrix4fc pose, GlyphRun line, float x, float y, int light, int background, Fog fog, boolean seeThrough) {
        draw(pose,line,x,y,light,32f/255,fog,seeThrough ? Style.TEXT_XRAY : Style.TEXT,
                seeThrough ? Style.GLYPH_XRAY : Style.GLYPH,background);
        if (background!=0 && line.background==null)
            background(pose,x-1,y-1,x+line.width+1,y+9,background,fog,seeThrough);
        if (seeThrough) draw(pose,line,x,y,light,1,fog,false);
    }

    private void draw(Matrix4fc pose, GlyphRun line, float x, float y, int light, float alpha, Fog fog,
                      Style intensity, Style colored, int background) {
        int total=line.size()+(background!=0 && line.background!=null ? 1:0);
        for (int first=0;first<total;) {
            var glyph=first<line.size()?line.get(first).glyph:line.background;
            graph.batch(Slot.MAIN,glyph.intensity()?intensity:colored,glyph.sprite().texture(),fog);
            first=batch.collect(pose,line,first,x,y,alpha,background);
            for (int i=0;i<batch.size();i++) {
                var q=batch.get(i);
                var s=q.sprite;
                graph.vertex(q.a.x,q.a.y,q.a.z,q.color,s.u0(),s.v0(),light);
                graph.vertex(q.b.x,q.b.y,q.b.z,q.color,s.u0(),s.v1(),light);
                graph.vertex(q.c.x,q.c.y,q.c.z,q.color,s.u1(),s.v1(),light);
                graph.vertex(q.d.x,q.d.y,q.d.z,q.color,s.u1(),s.v0(),light);
            }
        }
    }

    private void vertex(Matrix4fc pose,float x,float y,float z,int color,float u,float v,int light) {
        pose.transformPosition(x,y,z,p);
        graph.vertex(p.x,p.y,p.z,color,u,v,light);
    }
}

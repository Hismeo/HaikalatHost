package com.haikalat.host.renderer.model;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.resource.mesh.GeometryBuffer;
import com.haikalat.host.renderer.resource.material.Style;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

public final class WorldText {
    private final GeometryBuffer geometry;
    private final Vector3f p = new Vector3f();

    public WorldText(GeometryBuffer geometry) { this.geometry=geometry; }

    private void background(Matrix4fc pose, float x0, float y0, float x1, float y1, int color, Fog fog, boolean seeThrough) {
        geometry.batch(Slot.MAIN,seeThrough ? Style.XRAY : Style.TEXT_BACKGROUND,0,fog);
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
        if (background!=0 && line.background==null && line.backgroundKey==0)
            background(pose,x-1,y-1,x+line.width+1,y+9,background,fog,seeThrough);
        if (seeThrough) draw(pose,line,x,y,light,1,fog,false);
    }

    private void draw(Matrix4fc pose, GlyphRun line, float x, float y, int light, float alpha, Fog fog,
                      Style intensity, Style colored, int background) {
        if (line.size() != 0 || background != 0)
            geometry.text(pose, line, x, y, light, alpha, fog, intensity, colored, background);
    }

    private void vertex(Matrix4fc pose,float x,float y,float z,int color,float u,float v,int light) {
        pose.transformPosition(x,y,z,p);
        geometry.vertex(p.x,p.y,p.z,color,u,v,light);
    }
}

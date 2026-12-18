package com.haikalat.host.renderer.model;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.scene.Color;
import com.haikalat.host.renderer.scene.QuadPermutation;
import java.util.Arrays;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** Each contiguous font sheet is one translucent batch. Its background is a white
 * glyph in the same batch, so it can fall between letters in the depth order. */
final class GlyphQuads {
    static final class Quad {
        final Vector3f a=new Vector3f(), b=new Vector3f(), c=new Vector3f(), d=new Vector3f();
        Sprite sprite;
        int color;
    }

    private final QuadPermutation sorter = new QuadPermutation();
    private Quad[] quads = new Quad[32];
    private float[] distances = new float[32];
    private int[] order = new int[32];
    private int count;
    private final Vector3f center = new Vector3f();

    private Quad next(GlyphRun.Glyph glyph, int color) {
        if (count==quads.length) {
            quads=Arrays.copyOf(quads,2*count);
            distances=Arrays.copyOf(distances,2*count);
            order=new int[2*count];
        }
        Quad q=quads[count];
        if (q==null) quads[count]=q=new Quad();
        q.sprite=glyph.sprite();
        q.color=color;
        count++;
        return q;
    }

    private static boolean sameSheet(GlyphRun.Glyph a,GlyphRun.Glyph b) {
        return a.intensity()==b.intensity() && a.sprite().texture()==b.sprite().texture();
    }

    int collect(Matrix4fc pose, GlyphRun line, int from, float x, float y, float alpha, int background) {
        count=0;
        int i=from;
        var sheet=from<line.size()?line.get(from).glyph:line.background;
        for (;i<line.size();i++) {
            var e=line.get(i);
            var g=e.glyph;
            if (!sameSheet(sheet,g)) break;
            float upper=e.italic?1-.25f*g.y0():0, lower=e.italic?1-.25f*g.y1():0;
            float top=y+e.y+g.y0(), bottom=y+e.y+g.y1();
            int color=Color.alpha(e.rgba,alpha);
            for (int j=0;j<(e.bold==0?1:2);j++) {
                Quad q=next(g,color);
                float left=x+e.x+g.x0()+j*e.bold, right=x+e.x+g.x1()+j*e.bold;
                pose.transformPosition(left+upper,top,0,q.a);
                pose.transformPosition(left+lower,bottom,0,q.b);
                pose.transformPosition(right+lower,bottom,0,q.c);
                pose.transformPosition(right+upper,top,0,q.d);
            }
        }
        if (i==line.size() && background!=0 && line.background!=null && sameSheet(sheet,line.background)) {
            Quad q=next(line.background,background);
            float left=x-1, right=x+line.width+1;
            pose.transformPosition(left,y+9,.01f,q.a);
            pose.transformPosition(right,y+9,.01f,q.b);
            pose.transformPosition(right,y-1,.01f,q.c);
            pose.transformPosition(left,y-1,.01f,q.d);
            i++;
        }
        for (int j=0;j<count;j++) {
            Quad q=quads[j];
            distances[j]=center.set(q.a).add(q.c).mul(.5f).lengthSquared();
        }
        sorter.sort(distances,order,count);
        return i;
    }

    int size() { return count; }
    Quad get(int i) { return quads[order[i]]; }
}

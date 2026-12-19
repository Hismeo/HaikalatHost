package com.haikalat.host.renderer.model;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.resource.mesh.GeometryBuffer;
import com.haikalat.host.renderer.resource.material.Style;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import java.util.Arrays;

import static java.lang.Float.floatToRawIntBits;
import static java.lang.Float.intBitsToFloat;

/** Fixed sheets survive intervening callbacks. Only resource geometry may be retained.
 * Mutable stack colors and model transforms are sampled before returning to the game. */
final class FixedSheet {
    private static final class Entry {
        final Matrix4f pose=new Matrix4f();
        Matrix4f normals;
        boolean distinct;
        Geometry shape;
        Sprite atlas;
        int texture,light,tint,first;
    }
    private final Style style;
    private Entry[] entries=new Entry[16];
    private int[] vertices=new int[128];
    private int count,words;
    private Entry current;

    FixedSheet(Style style) { this.style=style; }
    boolean pending() { return count!=0; }

    private Entry next(int texture) {
        if (count==entries.length) entries=Arrays.copyOf(entries,count*2);
        if (entries[count]==null) entries[count]=new Entry();
        current=entries[count++];
        current.first=words;
        current.texture=texture;
        return current;
    }

    void shape(Geometry shape, Matrix4fc pose, Matrix4fc basis, int texture, int light, int tint, Sprite atlas) {
        Entry entry=next(texture);
        entry.shape=shape;
        entry.atlas=atlas;
        entry.pose.set(pose);
        entry.distinct=basis!=pose;
        if (entry.distinct) {
            if (entry.normals==null) entry.normals=new Matrix4f();
            entry.normals.set(basis);
        }
        entry.light=light;
        entry.tint=tint;
    }

    void vertex(int texture,float x,float y,float z,int color,float u,float v,int light) {
        if (current==null || current.shape!=null || current.texture!=texture) next(texture);
        if (words+7>vertices.length) vertices=Arrays.copyOf(vertices,vertices.length*2);
        vertices[words++]=floatToRawIntBits(x);
        vertices[words++]=floatToRawIntBits(y);
        vertices[words++]=floatToRawIntBits(z);
        vertices[words++]=color;
        vertices[words++]=floatToRawIntBits(u);
        vertices[words++]=floatToRawIntBits(v);
        vertices[words++]=light;
    }

    void flush(ModelDraw draw, GeometryBuffer geometry) {
        for (int i=0;i<count;i++) {
            Entry e=entries[i];
            draw.immediate(Slot.MAIN,style,e.texture,e.light,e.tint,e.atlas);
            if (e.shape!=null) {
                draw.geometry(e.shape,e.pose,e.distinct ? e.normals : e.pose);
            } else {
                int end=i+1<count?entries[i+1].first:words;
                for (int p=e.first;p<end;p+=7) {
                    geometry.vertex(intBitsToFloat(vertices[p]),intBitsToFloat(vertices[p+1]),intBitsToFloat(vertices[p+2]),
                            vertices[p+3],intBitsToFloat(vertices[p+4]),intBitsToFloat(vertices[p+5]),vertices[p+6]);
                }
            }
        }
        clear();
    }

    void clear() {
        for (int i=0;i<count;i++) {
            entries[i].shape=null;
            entries[i].atlas=null;
        }
        current=null;
        count=words=0;
    }
}

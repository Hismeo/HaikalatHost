package com.haikalat.host.renderer.item;

import com.haikalat.host.renderer.api.asset.ItemMesh;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.Color;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import java.util.Random;
import static java.lang.Float.intBitsToFloat;

public final class Items {
    private final Random random = new Random(0);
    private final Quaternionf rotation = new Quaternionf();
    private final Matrix4f pivot = new Matrix4f(), copy = new Matrix4f(), model = new Matrix4f();
    private final Matrix4f normals=new Matrix4f();
    private final ModelDraw draw;

    public Items(ModelDraw draw) { this.draw=draw; }

    public static int copies(int count) {
        return count<=1?1:count<=16?2:count<=32?3:count<=48?4:5;
    }

    public void dropped(ItemMesh item, Matrix4fc base, Slot target, int light, int outline) {
        int amount=copies(item.count);
        random.setSeed(item.seed);
        float step=item.volume ? 0 : .09375f*item.scaleZ;
        pivot.set(base).translate(0,item.bob+.25f*item.scaleY,0).rotate(rotation.rotationY(item.spin)).translate(0,0,-.5f*(amount-1)*step);
        for (int i=0; i<amount; i++) {
            copy.set(pivot);
            if (i!=0 && item.spread) {
                float radius=item.volume?.15f:.075f;
                copy.translate((random.nextFloat()*2-1)*radius,(random.nextFloat()*2-1)*radius,
                        item.volume?(random.nextFloat()*2-1)*radius:0);
            }
            single(item,copy,target,light,outline);
            pivot.translate(0,0,step);
        }
    }

    static Matrix4f position(ItemMesh item, Matrix4fc base, Matrix4f dst, Quaternionf scratch) {
        dst.set(base);
        if (item.standardTransform) {
            float degree=(float)(Math.PI/180.0);
            var a=item.rotation;
            var b=item.rightRotation;
            dst.translate(item.translation).rotate(scratch.rotationXYZ(a.x*degree,a.y*degree,a.z*degree));
            dst.scale(item.scale).rotate(scratch.rotationXYZ(b.x*degree,b.y*degree,b.z*degree));
        } else dst.mul(item.transform);
        return dst.translate(-.5f,-.5f,-.5f);
    }

    public void single(ItemMesh item, Matrix4fc base, Slot target, int light, int outline) {
        single(item,base,target,light,outline,0);
    }

    public void single(ItemMesh item, Matrix4fc base, Slot target, int light, int outline, int damage) {
        position(item,base,model,rotation);
        render(item,target,light,outline,damage,model);
    }

    /** Fixed displays scale their vertices without changing the normal matrix. */
    public void mounted(ItemMesh item,Matrix4fc pose,float scale,Slot target,int light,int outline,int damage) {
        position(item,copy.set(pose).scale(scale),model,rotation);
        normals.set(pose);
        if (item.standardTransform) {
            float degree=(float)(Math.PI/180.0);
            var a=item.rotation;
            var b=item.rightRotation;
            normals.rotate(rotation.rotationXYZ(a.x*degree,a.y*degree,a.z*degree));
            var s=item.scale;
            if (s.x!=s.y || s.x!=s.z || s.x<=0) normals.scale(s);
            normals.rotate(rotation.rotationXYZ(b.x*degree,b.y*degree,b.z*degree));
        } else normals.mul(item.transform);
        render(item,target,light,outline,damage,normals);
    }

    private void render(ItemMesh item,Slot target,int light,int outline,int damage,Matrix4fc basis) {
        Slot slot=item.material==ItemMesh.Material.SEPARATE_TRANSLUCENT ? target : Slot.MAIN;
        Style style=item.material==ItemMesh.Material.CUTOUT ? Style.SOLID : Style.ITEM;
        draw.material(slot,style,item.texture,light,-1);
        if (!draw.rigidItem(item,model,basis)) emit(item,0,false,basis);
        if (damage!=0) {
            draw.material(Slot.MAIN,Style.DAMAGE,damage,light,-1);
            emit(item,-1,false,basis);
        }
        if (item.glint!=0) {
            draw.material(slot,Style.GLINT,item.glint,light,-1);
            emit(item,-1,true,basis);
        }
        if (outline!=0) {
            draw.material(Slot.OUTLINE,Style.OUTLINE,item.texture,light,outline);
            if (!draw.rigidItem(item,model,basis)) emit(item,outline,true,basis);
        }
    }

    private void emit(ItemMesh item, int override, boolean flat,Matrix4fc basis) {
        if (!flat) draw.normals(basis);
        for (int i=0; i<item.size(); i++) {
            var face=item.face(i);
            int[] words=face.words;
            if (!flat && face.shaded) draw.shade(face.nx,face.ny,face.nz); else draw.flat();
            int color=flat?override:item.color(i);
            for (int v=0; v<32; v+=8) {
                draw.vertex(model,intBitsToFloat(words[v]),intBitsToFloat(words[v+1]),intBitsToFloat(words[v+2]),
                        flat ? color : color==-1 ? words[v+3] : Color.multiply(color,words[v+3]),
                        intBitsToFloat(words[v+4]),intBitsToFloat(words[v+5]));
            }
        }
    }
}

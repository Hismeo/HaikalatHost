package com.haikalat.host.renderer.model;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.ItemMesh;
import com.haikalat.host.renderer.api.asset.Model;
import com.haikalat.host.renderer.api.asset.Part;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.resource.mesh.GeometryBuffer;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.resource.material.ModelLight;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.util.Arrays;

public final class ModelDraw {
    private final GeometryBuffer geometry;
    private final Matrix4f group = new Matrix4f();
    private Matrix4f[] stack = new Matrix4f[12];
    private final Matrix3f normal = new Matrix3f();
    private final Quaternionf rotation = new Quaternionf();
    private final Vector3f p = new Vector3f();
    private Fog fog;
    private boolean dark, unitNormals;
    private int light, vertexLight, tint;
    private Style style;
    private Sprite atlas;
    private float glint;
    private int projected;
    private final FixedSheet[] shared=new FixedSheet[Style.values().length];
    private FixedSheet tail;
    private int tailTexture;
    private final FixedSheet patterns=new FixedSheet(Style.BANNER_PATTERN);
    private final FixedSheet items=new FixedSheet(Style.ITEM);
    private final FixedSheet armorFoil=new FixedSheet(Style.ARMOR_GLINT);
    private final FixedSheet itemFoil=new FixedSheet(Style.GLINT);
    private final FixedSheet water=new FixedSheet(Style.WATER_MASK);
    private FixedSheet pending;
    private int pendingTexture;

    public ModelDraw(GeometryBuffer geometry) { this.geometry=geometry; }
    public void frame(Fog fog, boolean dark) { this.fog=fog; this.dark=dark; }
    public Fog fog() { return fog; }
    public void time(float time) { glint=time; }

    public void atlas(Sprite icon, int light) {
        atlas(icon,light,Style.MODEL,-1);
    }

    public void atlas(Sprite icon, int light, Style style, int tint) {
        material(Slot.MAIN,style,icon.texture(),light,tint);
        atlas=icon;
    }

    /** An atlas with no dedicated game buffer shares its last run with all other
     * non-fixed block-entity materials. Fixed sheets may be interleaved. */
    public void sharedAtlas(Sprite icon, int light, Style style) {
        shared(style,icon.texture(),light);
        atlas=icon;
    }

    public void shared(Style style,int texture,int light) {
        int slot=style.ordinal();
        FixedSheet sheet=shared[slot];
        if (sheet==null) shared[slot]=sheet=new FixedSheet(style);
        if (sheet!=tail || texture!=tailTexture) endShared();
        pending=tail=sheet;
        pendingTexture=tailTexture=texture;
        materialState(style,light,-1);
    }

    public void material(Slot target, Style style, int texture, int light, int tint) {
        material(target,style,texture,light,tint,0);
    }

    public void material(Slot target,Style style,int texture,int light,int tint,int overlay) {
        if (target==Slot.MAIN && style==Style.GLOW) {
            shared(style,texture,light);
            return;
        }
        pending=target!=Slot.MAIN ? null : switch (style) {
            case ITEM -> items;
            case BANNER_PATTERN -> patterns;
            case ARMOR_GLINT -> armorFoil;
            case GLINT -> itemFoil;
            case WATER_MASK -> water;
            default -> null;
        };
        materialState(style,light,tint);
        if (pending==null) geometry.batch(target,style,texture,fog,1,overlay);
        else pendingTexture=texture;
    }

    void immediate(Slot target, Style style, int texture, int light, int tint, Sprite icon) {
        pending=null;
        materialState(style,light,tint);
        atlas=icon;
        geometry.batch(target,style,texture,fog);
    }

    private void materialState(Style style, int light, int tint) {
        this.light=vertexLight=light & ModelLight.LIGHT_MASK;
        this.tint=tint;
        this.style=style;
        atlas=null;
    }

    /** The last shared material is still pending at AFTER_BLOCK_ENTITIES. */
    public void endShared() {
        if (tail==null) return;
        tail.flush(this,geometry);
        tail=null;
    }

    public boolean hasSheets() {
        return tail!=null && tail.pending() || patterns.pending() || items.pending() || armorFoil.pending() || itemFoil.pending() || water.pending();
    }

    public void flushSheets() {
        endShared();
        items.flush(this,geometry);
        patterns.flush(this,geometry);
        armorFoil.flush(this,geometry);
        itemFoil.flush(this,geometry);
        water.flush(this,geometry);
    }

    public void discardSheets() {
        pending=null;
        if (tail!=null) tail.clear();
        tail=null;
        items.clear();
        patterns.clear();
        armorFoil.clear();
        itemFoil.clear();
        water.clear();
    }

    public void draw(Model model, Matrix4fc base) {
        if (model.head.length != 0) {
            group.set(base).scale(model.headScale).translate(0,model.headY,model.headZ);
            for (var part : model.head) draw(part,group,null,0);
        }
        group.set(base).scale(model.bodyScale).translate(0,model.bodyY,0);
        for (var part : model.body) draw(part,group,null,0);
    }

    public Matrix4f transform(Matrix4f result, Matrix4fc parent, Part part) {
        return transform(result,parent,part,0);
    }

    public Matrix4f transform(Matrix4f result, Matrix4fc parent, Part part, float offsetX) {
        result.set(parent).translate(part.x+offsetX,part.y,part.z);
        if (part.rx!=0 || part.ry!=0 || part.rz!=0) result.rotate(rotation.rotationZYX(part.rz,part.ry,part.rx));
        if (part.sx!=1 || part.sy!=1 || part.sz!=1) result.scale(part.sx,part.sy,part.sz);
        return result;
    }

    public void draw(Part part, Matrix4fc parent) { draw(part,parent,null,0); }

    /** A uniform anti-z-fighting scale changes positions but leaves the lighting basis alone. */
    public void drawAtlas(Part part, Matrix4fc parent, Matrix4fc basis) {
        if (atlas==null) throw new IllegalStateException("Missing model atlas");
        draw(part,parent,basis,0);
    }

    private Matrix4f level(int depth) {
        if (depth >= stack.length) stack=Arrays.copyOf(stack,stack.length*2);
        if (stack[depth]==null) stack[depth]=new Matrix4f();
        return stack[depth];
    }

    private void draw(Part part, Matrix4fc parent, Matrix4fc normalParent, int depth) {
        if (!part.visible) return;
        Matrix4f pose=transform(level(depth++),parent,part);
        Matrix4f basis=normalParent==null ? null : transform(level(depth++),normalParent,part);
        if (!part.hidden) {
            if (basis==null) geometry(part.mesh,pose);
            else if (part.mesh != Geometry.EMPTY && !geometry.model(part.mesh,atlas,pose,basis,tint,light,dark))
                emit(part.mesh.data(),pose,basis);
        }
        for (var child : part.children) draw(child,pose,basis,depth);
    }

    public void geometry(Geometry mesh, Matrix4fc pose) {
        geometry(mesh,pose,pose);
    }

    /** Positive uniform scale changes the vertices but leaves normals untouched. */
    public void geometry(Geometry mesh, Matrix4fc pose, Matrix4fc basis) {
        float[] data=mesh.data();
        if (data.length==0) return;
        if (pending!=null) {
            pending.shape(mesh,pose,basis,pendingTexture,light,tint,atlas);
            return;
        }
        if (geometry.model(mesh,atlas,pose,basis,tint,light,dark)) return;
        emit(data,pose,basis);
    }

    private void emit(float[] data, Matrix4fc pose, Matrix4fc basis) {
        normals(basis);
        for (int face=0; face<data.length; face+=Geometry.STRIDE) {
            shade(data[face],data[face+1],data[face+2]);
            for (int i=face+3; i<face+Geometry.STRIDE; i+=5)
                vertex(pose,data[i],data[i+1],data[i+2],tint,data[i+3],data[i+4]);
        }
    }

    public boolean rigidItem(ItemMesh item, Matrix4fc pose, Matrix4fc basis) {
        if (pending!=null) {
            Geometry shape=item.shape();
            if (shape==Geometry.EMPTY) return false;
            pending.shape(shape,pose,basis,pendingTexture,light,item.uniformColor(),null);
            return true;
        }
        if (!geometry.acceptsModel()) return false;
        Geometry shape=item.shape();
        return shape!=Geometry.EMPTY && geometry.model(shape,null,pose,basis,
                style==Style.OUTLINE ? tint : item.uniformColor(),light,dark);
    }

    public void normals(Matrix4fc pose) { unitNormals=ModelLight.normalMatrix(pose,normal); }
    public void flat() { vertexLight=light; }
    public void shade(float x,float y,float z) {
        if (!style.light && style!=Style.DAMAGE) return;
        normal.transform(x,y,z,p);
        if (!unitNormals && p.lengthSquared()>1e-8f) p.normalize();
        if (style==Style.DAMAGE)
            projected = Math.abs(p.y) >= Math.max(Math.abs(p.x),Math.abs(p.z)) ? 1 : Math.abs(p.x)>Math.abs(p.z) ? 0 : 2;
        else vertexLight=ModelLight.pack(light,p.x,p.y,p.z,dark);
    }

    public void vertex(Matrix4fc pose,float x,float y,float z,int rgba,float u,float v) {
        pose.transformPosition(x,y,z,p);
        if (style==Style.DAMAGE) {
            u = projected==0 ? -z : x;
            v = projected==1 ? z : -y;
        } else if (style.blend==Style.Blend.GLINT) {
            float a=(u*.9297883f-v*.3680947f)*8;
            v=(u*.3680947f+v*.9297883f)*8+glint/600;
            u=a-glint/220;
        } else if (atlas!=null) {
            u=atlas.u(u);
            v=atlas.v(v);
        }
        if (pending!=null) pending.vertex(pendingTexture,p.x,p.y,p.z,rgba,u,v,vertexLight);
        else geometry.vertex(p.x,p.y,p.z,rgba,u,v,vertexLight);
    }
}

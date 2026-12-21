package com.haikalat.host.renderer.entity;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.ItemMesh;
import com.haikalat.host.renderer.api.asset.Model;
import com.haikalat.host.renderer.api.asset.Part;
import com.haikalat.host.renderer.api.input.EntityBatch;
import com.haikalat.host.renderer.entity.animation.ElytraPose;
import com.haikalat.host.renderer.api.input.EntityBatch.*;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.entity.animation.BodyPose;
import com.haikalat.host.renderer.entity.layer.Effects;
import com.haikalat.host.renderer.entity.layer.Leash;
import com.haikalat.host.renderer.entity.render.Projectiles;
import com.haikalat.host.renderer.entity.render.Paintings;
import com.haikalat.host.renderer.entity.render.BlockDisplays;
import com.haikalat.host.renderer.entity.render.Vehicles;
import com.haikalat.host.renderer.external.ExternalBarrier;
import com.haikalat.host.renderer.resource.mesh.GeometryBuffer;
import com.haikalat.host.renderer.item.Items;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.model.WorldText;
import com.haikalat.host.renderer.resource.material.ModelLight;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.TerrainWorld;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;

import java.lang.invoke.MethodHandles;

public final class Entities implements Visitor, Layers {
    static {
        // Resolve CPU model types here to keep JAR reads off the first visible draw.
        try {
            var lookup = MethodHandles.lookup();
            lookup.ensureInitialized(BodyPose.class);
            lookup.ensureInitialized(Kind.class);
            lookup.ensureInitialized(EntityBatch.Layer.class);
            lookup.ensureInitialized(Model.class);
            lookup.ensureInitialized(Geometry.class);
            lookup.ensureInitialized(ModelLight.class);
        } catch (IllegalAccessException inaccessible) {
            throw new ExceptionInInitializerError(inaccessible);
        }
    }

    private static final Quaternionfc HAND_DOWN = new Quaternionf().rotationX(-(float)Math.PI/2);
    private static final Quaternionfc HAND_FLIP = new Quaternionf().rotationY((float)Math.PI);
    private final Frustum frustum;
    private final TerrainWorld terrain;
    private final GeometryBuffer geometry;
    private final ExternalBarrier gateway;
    private final Counters stats;
    private final ModelDraw draw;
    private final Items items;
    private final Projectiles projectiles;
    private final Paintings paintings;
    private final BlockDisplays displays;
    private final Effects effects;
    private final Leash leash;
    private final State state=new State();
    private final Motion motion=new Motion();
    private final Quaternionf bodyTurn=new Quaternionf();
    private final Matrix4f base=new Matrix4f(), pose=new Matrix4f(), layerPose=new Matrix4f();
    private EntityBatch batch;
    private FrameInput frame;
    private Slot target;
    private boolean outlines;

    public Entities(Frustum frustum,TerrainWorld terrain,GeometryBuffer geometry,ExternalBarrier gateway,
                    Counters stats,ModelDraw draw,WorldText text) {
        this.frustum=frustum;
        this.terrain=terrain;
        this.geometry=geometry;
        this.gateway=gateway;
        this.stats=stats;
        this.draw=draw;
        items=new Items(draw);
        projectiles=new Projectiles(draw);
        paintings=new Paintings(draw);
        displays=new BlockDisplays(draw,items,gateway);
        effects=new Effects(draw,text);
        leash=new Leash(geometry::vertex);
    }

    public boolean collect(FrameInput frame,EntityBatch input) {
        this.frame=frame;
        batch=input;
        target=Slot.ITEMS;
        outlines=false;
        try {
            batch.visit(this);
            return outlines;
        } finally {
            this.frame=null;
            batch=null;
        }
    }

    private boolean visible(Row row) {
        if (row.camera && !row.detached && !row.sleeping || row.localHidden) return false;
        if (!EntityVisibility.intersects(row,frame,batch,frustum) && !batch.carriesViewer()) return false;
        int sy=(int)Math.floor(row.y)>>4;
        return sy<frame.minSection() || sy>=frame.maxSection()
                || terrain.compiled((int)Math.floor(row.x)>>4,sy,(int)Math.floor(row.z)>>4);
    }

    @Override public void accept(Row row) {
        if (!visible(row)) { stats.culledEntities++; return; }
        stats.renderedEntities++;
        batch.motion(row);
        State s=state;
        float t=s.tick=row.frozen?row.frozenTick:row.tick;
        s.x=row.age==0 ? row.x : row.oldX+t*(row.x-row.oldX);
        s.y=row.age==0 ? row.y : row.oldY+t*(row.y-row.oldY);
        s.z=row.age==0 ? row.z : row.oldZ+t*(row.z-row.oldZ);
        s.yaw=BodyPose.angle(row.oldYaw,row.yaw,t);
        s.pitch=row.oldPitch+(row.pitch-row.oldPitch)*t;
        s.bob=row.age+t;
        s.age=row.age;
        s.bodyTint=-1;
        s.adjustment=Adjustment.NONE;
        s.rig=EntityBatch.Rig.CUSTOM;
        s.name.clear();
        batch.sample(s);
        outlines |= s.outline!=0 || s.customOutline;
        base.translation((float)(s.x-frame.x())+s.offsetX,(float)(s.y-frame.y())+s.offsetY,(float)(s.z-frame.z())+s.offsetZ);
        if (s.kind==Kind.EXTENSION) {
            gateway.beforeObject();
            try { batch.extension(s,base); }
            finally { gateway.returned(); }
        } else {
            boolean accepted=true, finished=false;
            if (s.kind==Kind.LIVING) {
                accepted=batch.beginLiving(s,base);
                gateway.returned();
            }
            if (accepted) {
                switch (s.kind) {
                    case LIVING -> finished=living(s,row);
                    case DROPPED -> items.dropped(s.item,base,target,s.light,s.outline);
                    case THROWN -> {
                        if (row.age>=2 || base.m30()*base.m30()+base.m31()*base.m31()+base.m32()*base.m32()>=12.25f) {
                            pose.set(base).scale(s.textureScale).rotate(frame.rotation());
                            items.single(s.item,pose,target,s.light,s.outline);
                        }
                    }
                    case ORB -> projectiles.orb(s,base,frame);
                    case PAINTING -> paintings.emit(batch,s,base);
                    case TNT -> displays.tnt(s,base,frame.blockAtlas());
                    case FRAME -> {
                        // A frame's name event precedes both its board and its item event.
                        batch.name(s,base);
                        effects.name(s,frame,base);
                        gateway.returned();
                        displays.frame(batch,s,base,frame.blockAtlas(),target);
                    }
                    case ARROW -> projectiles.arrow(s,base);
                    case BOAT, MINECART -> {
                        Vehicles.transform(s,base,pose,bodyTurn);
                        if (s.kind==Kind.BOAT) Vehicles.paddles(s,motion);
                        else displays.cargo(s,pose,frame.blockAtlas());
                        material(batch.animate(s,motion),s.texture,Layer.OPAQUE,-1);
                        if (s.kind==Kind.BOAT && s.waterPatch!=null) {
                            draw.material(Slot.MAIN,Style.WATER_MASK,0,s.light,-1);
                            draw.draw(s.waterPatch,pose);
                        }
                    }
                    default -> throw new IllegalStateException("Unregistered entity kind");
                }
                // These callbacks share the native buffer source. Geometry is still batched until the entity boundary.
                if (s.tether.attached) {
                    geometry.batch(Slot.MAIN,Style.MODEL,0,draw.fog());
                    leash.emit(s.tether,s.light,base);
                }
                if (s.kind!=Kind.FRAME && !finished) {
                    batch.name(s,base);
                    effects.name(s,frame,base);
                }
            }
            if (s.kind==Kind.LIVING && !finished) batch.endLiving(s,accepted);
            gateway.returned();
        }
        double x=row.x-frame.x(), y=row.y-frame.y(), z=row.z-frame.z();
        double falloff=1-(x*x+y*y+z*z)/256;
        batch.effects(s,falloff>0);
        if (s.flames) effects.fire(s,frame,base);
        if (s.shadowRadius>0) effects.shadow(batch,s,frame,(float)(falloff*s.shadowStrength));
    }

    private boolean living(State s, Row row) {
        int x=(int)Math.floor(row.x)>>4, y=(int)Math.floor(row.y)>>4, z=(int)Math.floor(row.z)>>4;
        boolean blocked=!s.hidden && frame.smartCulling() && !frame.debug() && EntityVisibility.ordinary(row,s)
                && terrain.collector().occluded(frame,x,y,z) && batch.canHideBody() && terrain.drained();
        if (blocked) {
            Model unposed=batch.boundedBody(s);
            if (unposed!=null && EntityVisibility.contained(row,unposed,batch.boundedLayer(),base,frame,x,y,z,s)
                    && batch.finishHidden(s)) {
                stats.occludedBodies++;
                stats.skippedBodyPoses++;
                return true;
            }
        }
        BodyPose.motion(s,motion);
        BodyPose.apply(s,motion,base,pose,bodyTurn);
        var model=batch.animate(s,motion);
        if (blocked && terrain.drained() && EntityVisibility.contained(row,model,pose,frame,x,y,z)) {
            stats.occludedBodies++;
        } else if (!s.hidden || s.ghost || s.outline!=0) {
            Layer body=s.ghost ? Layer.TRANSPARENT : s.rig==Rig.PLAYER ? Layer.SKIN : Layer.OPAQUE;
            material(model,s.texture,body,s.ghost ? (s.bodyTint&0xffffff)|0x26000000 : s.bodyTint);
        }
        if (!s.spectator) batch.layers(s,motion,pose,this);
        return false;
    }

    @Override public void material(Model model,int texture,Layer layer,int tint) {
        material(model,texture,layer,tint,pose);
    }

    private void material(Model model,int texture,Layer layer,int tint,Matrix4fc pose) {
        State s=state;
        Style style=switch(layer) {
            case OPAQUE -> Style.MODEL;
            case ARMOR -> Style.OFFSET_MODEL;
            case SKIN, TRANSPARENT -> Style.TRANSPARENT;
            case EMISSIVE -> Style.EMISSIVE;
            case GLINT -> Style.ARMOR_GLINT;
        };
        int overlay=layer==Layer.OPAQUE || layer==Layer.SKIN || layer==Layer.TRANSPARENT ? overlay(s.injured,s.whiten):0;
        if (!s.hidden || s.ghost || layer==Layer.EMISSIVE) {
            draw.material(layer==Layer.TRANSPARENT?target:Slot.MAIN,style,texture,s.light,tint,overlay);
            draw.draw(model,pose);
        }
        if (s.outline!=0 && layer!=Layer.GLINT && layer!=Layer.EMISSIVE) {
            draw.material(Slot.OUTLINE,Style.OUTLINE,texture,s.light,s.outline);
            draw.draw(model,pose);
        }
    }

    // Red damage covers the white flash. Preserve the game's 16-column opacity quantization.
    static int overlay(boolean hurt,float white) {
        if (hurt) return -1;
        if (!(white>0)) return 0;
        int column=(int)(Math.min(1,white)*15f);
        return 255-(int)((1-column/15f*.75f)*255f);
    }

    @Override public void flower(Part arm,Geometry block) {
        displays.flower(state,block,draw.transform(layerPose,pose,arm),frame.blockAtlas());
    }

    @Override public void carried(Geometry block) {
        displays.carried(state,block,pose,frame.blockAtlas());
    }

    @Override public void hand(Part arm,ItemMesh item,boolean left,float gripOffset) {
        layerPose.set(pose);
        if (state.young) layerPose.translate(0,.75f,0).scale(.5f);
        draw.transform(layerPose,layerPose,arm,left ? -gripOffset : gripOffset).rotate(HAND_DOWN).rotate(HAND_FLIP)
                .translate((left?-1:1)/16f,.125f,-.625f);
        items.single(item,layerPose,target,state.light,state.outline);
    }

    @Override public void cape(Part part,int texture,float lift,float swing,float sideways) {
        float deg=(float)Math.PI/180;
        layerPose.set(pose).translate(0,0,.125f).rotateX((6+swing*.5f+lift)*deg)
                .rotateZ(sideways*.5f*deg).rotateY((180-sideways*.5f)*deg);
        draw.material(Slot.MAIN,Style.MODEL,texture,state.light,-1);
        draw.draw(part,layerPose);
    }

    @Override public void outfit(Model model,Part head,Outfit layers) {
        boolean visible=head.visible;
        try {
            head.visible=layers.jobHat==Hat.NONE || layers.jobHat==Hat.PARTIAL && layers.localHat!=Hat.FULL;
            material(model,layers.local,Layer.OPAQUE,-1);
        } finally {
            head.visible=visible;
        }
        if (layers.job!=0) material(model,layers.job,Layer.OPAQUE,-1);
        if (layers.badge!=0) material(model,layers.badge,Layer.OPAQUE,-1);
    }

    @Override public void wings(Model model,Wings wings,int texture,int glint) {
        ElytraPose.apply(model.body[0],model.body[1],wings);
        layerPose.set(pose).translate(0,0,.125f);
        material(model,texture,Layer.ARMOR,-1,layerPose);
        if (glint!=0) material(model,glint,Layer.GLINT,-1,layerPose);
    }

    @Override public void beforeExtension() { gateway.beforeObject(); }
    @Override public void afterExtension() { gateway.returned(); }
}

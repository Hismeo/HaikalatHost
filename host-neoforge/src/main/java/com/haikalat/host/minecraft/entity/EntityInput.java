package com.haikalat.host.minecraft.entity;

import com.haikalat.host.minecraft.model.TextureKeys;
import com.haikalat.host.minecraft.access.EntityAccess;
import com.haikalat.host.diagnostics.DrawCoverage;
import com.haikalat.host.minecraft.model.Assets;
import com.haikalat.host.minecraft.model.BlockFigures;
import com.haikalat.host.minecraft.model.Items;
import com.haikalat.host.minecraft.model.Models;
import com.haikalat.host.minecraft.model.WorldFont;
import com.haikalat.host.minecraft.scene.PackedLight;
import com.haikalat.host.minecraft.neoforge.render.EntityEvents;
import com.haikalat.host.minecraft.neoforge.stage.StageDelivery;
import com.haikalat.host.renderer.api.asset.Model;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.input.EntityBatch;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.CowModel;
import net.minecraft.client.model.PigModel;
import net.minecraft.client.model.SheepModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.WaterPatchModel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.Cod;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.Salmon;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.animal.Squid;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.decoration.Painting;
import net.minecraft.world.entity.decoration.PaintingVariant;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.ItemSupplier;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.vehicle.MinecartTNT;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.chunk.LevelChunk;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import java.lang.invoke.MethodHandles;
import java.util.IdentityHashMap;

/** The mutable cursor is never retained by the renderer. Native poses are needed only at extension points. */
@SuppressWarnings({"unchecked","rawtypes"})
public final class EntityInput implements EntityBatch {
    static {
        // Resolve CPU model types here to keep JAR reads off the first visible draw.
        try {
            var lookup = MethodHandles.lookup();
            lookup.ensureInitialized(LivingVariants.class);
            lookup.ensureInitialized(LivingData.class);
            lookup.ensureInitialized(BipedData.class);
        } catch (IllegalAccessException inaccessible) {
            throw new ExceptionInInitializerError(inaccessible);
        }
    }

    private static final ResourceLocation SHADOW=ResourceLocation.withDefaultNamespace("textures/misc/shadow.png");
    private final Row row=new Row();
    private final Minecraft game;
    private final TextureKeys textures;
    private final ClientLevel level;
    private final RenderBuffers buffers;
    private final Models models;
    private final Items items;
    private final BlockFigures figures;
    private ItemStack frameStack;
    private BakedModel frameModel;
    private final EntityEvents events;
    private final EntityLayers layers;
    private final DrawCoverage.Category coverage, animations;
    private final BlockPos.MutableBlockPos block=new BlockPos.MutableBlockPos();
    private final PoseStack pose=new PoseStack();
    private final Matrix4f temp=new Matrix4f();
    private Camera camera;
    private Frustum frustum;
    private DeltaTracker delta;
    private boolean outlines;
    private Entity entity;
    private VisibilityRules policy;
    private Entity leashHolder;
    private EntityRenderer renderer;
    private EntityModel model;
    private MultiBufferSource output;
    private final IdentityHashMap<PaintingVariant,Sprite> paintings=new IdentityHashMap<>();
    private Sprite fire0,fire1,back;
    private int shadowTexture;
    private LevelChunk shadowColumn;
    private int shadowX,shadowZ;

    public EntityInput(Minecraft game, TextureKeys textures, ClientLevel level, RenderBuffers buffers, Models models, Items items, WorldFont font,
                       DrawCoverage coverage) {
        this.game = game;
        this.textures = textures;
        this.level=level;
        this.buffers=buffers;
        this.models=models;
        this.items=items;
        figures=new BlockFigures(game);
        events=new EntityEvents(game,font);
        layers=new EntityLayers(game,textures,models,items,figures,coverage.layers,coverage.animation);
        this.coverage=coverage.entities;
        this.animations=coverage.animation;
    }

    public void prepare(Camera camera, Frustum frustum, DeltaTracker delta, boolean outlines) {
        this.camera=camera;
        this.frustum=frustum;
        this.delta=delta;
        this.outlines=outlines;
    }

    public void release() {
        camera = null;
        frustum = null;
        delta = null;
    }

    @Override public void visit(Visitor visitor) {
        var eye=camera.getPosition();
        row.tick=delta.getGameTimeDeltaPartialTick(true);
        row.frozenTick=delta.getGameTimeDeltaPartialTick(false);
        row.detached=camera.isDetached();
        try {
            for (var e : level.entitiesForRendering()) {
                entity=e;
                renderer=game.getEntityRenderDispatcher().getRenderer(e);
                policy=VisibilityRules.renderer(renderer);
                leashHolder=null;
                row.x=e.getX(); row.y=e.getY(); row.z=e.getZ();
                row.camera=e==camera.getEntity();
                row.sleeping=row.camera && e instanceof LivingEntity living && living.isSleeping();
                row.localHidden=e instanceof LocalPlayer && !row.camera && (e!=game.player || e.isSpectator());
                if (policy!=VisibilityRules.STANDARD) {
                    // The whole predicate, including distance and leash checks, belongs to the override.
                    row.range=Range.EXTERNAL;
                    row.inRange=renderer.shouldRender(e,frustum,eye.x,eye.y,eye.z);
                    row.noCull=true;
                } else {
                    row.noCull=e.noCulling;
                    row.range=VisibilityRules.distance(e);
                    if (row.range==Range.EXTERNAL) row.inRange=e.shouldRender(eye.x,eye.y,eye.z);
                    else {
                        row.size=e.getBoundingBox().getSize();
                        row.viewScale=Entity.getViewScale();
                    }
                }
                visitor.accept(row);
            }
        } finally {
            entity=null;
            leashHolder=null;
            renderer=null;
            model=null;
            output=null;
            frameStack=null;
            frameModel=null;
            shadowColumn=null;
        }
    }

    private int texture(ResourceLocation location) { return textures.key(location); }
    private static void bounds(Row row, Entity e) {
        var box=e.getBoundingBoxForCulling();
        row.minX=box.minX; row.minY=box.minY; row.minZ=box.minZ;
        row.maxX=box.maxX; row.maxY=box.maxY; row.maxZ=box.maxZ;
    }

    @Override public void bounds(Row row) { bounds(row,entity); }

    @Override public boolean leashBounds(Row row) {
        if (!(entity instanceof Leashable leash)) return false;
        leashHolder=leash.getLeashHolder();
        if (leashHolder==null) return false;
        bounds(row,leashHolder);
        return true;
    }

    @Override public boolean carriesViewer() {
        return game.player!=null && entity.hasIndirectPassenger(game.player);
    }

    @Override public void motion(Row row) {
        row.age=entity.tickCount;
        row.oldX=entity.xOld; row.oldY=entity.yOld; row.oldZ=entity.zOld;
        row.yaw=entity.getYRot(); row.oldYaw=entity.yRotO;
        row.pitch=entity.getXRot(); row.oldPitch=entity.xRotO;
        row.frozen=level.tickRateManager().isEntityFrozen(entity);
    }

    @Override public void sample(State s) {
        var e=entity;
        s.id=e.getId();
        s.width=e.getBbWidth(); s.height=e.getBbHeight();
        var offset=renderer.getRenderOffset(e,s.tick);
        s.offsetX=(float)offset.x; s.offsetY=(float)offset.y; s.offsetZ=(float)offset.z;
        s.light=renderer.getPackedLightCoords(e,s.tick);
        s.hidden=e.isInvisible();
        s.ghost=s.hidden && !e.isInvisibleTo(game.player);
        s.spectator=e.isSpectator();
        s.outline=outlines && game.shouldEntityAppearGlowing(e) ? Assets.rgba(e.getTeamColor()|0xff000000):0;
        s.customOutline=outlines && s.outline==0 && e.hasCustomOutlineRendering(game.player);
        if (s.outline!=0) {
            var destination=buffers.outlineBufferSource();
            destination.setColor(s.outline&255,s.outline>>>8&255,s.outline>>>16&255,255);
            output=destination;
        } else output=buffers.bufferSource();
        s.kind=Kind.EXTENSION;
        s.tether.attached=false;
        s.injured=false;
        s.whiten=0;
        if (policy==VisibilityRules.EXTERNAL) {
            coverage.route(renderer.getClass(),false);
            return;
        }
        if (e instanceof ItemEntity dropped && renderer instanceof ItemEntityRenderer) {
            if (items.dropped(dropped,s.tick,s.item)) s.kind=Kind.DROPPED;
        } else if (e instanceof ItemSupplier projectile && renderer instanceof ThrownItemRenderer<?> thrown) {
            if (items.read(projectile.getItem(),null,e.getId(),ItemDisplayContext.GROUND,false,s.item)) {
                s.kind=Kind.THROWN;
                s.textureScale=thrown.scale;
            }
        } else if (e instanceof PrimedTnt tnt && renderer.getClass()==TntRenderer.class) {
            var display=s.display;
            display.block=figures.block(tnt.getBlockState());
            if (display.block!=null) {
                display.fuse=tnt.getFuse();
                s.kind=Kind.TNT;
            }
        } else if (e instanceof ItemFrame frame && renderer.getClass()==ItemFrameRenderer.class) {
            frame(frame,s);
        } else if (e instanceof Painting painting && renderer.getClass()==PaintingRenderer.class) {
            art(painting,s);
        } else if (e instanceof ExperienceOrb orb && renderer instanceof ExperienceOrbRenderer) {
            s.kind=Kind.ORB;
            s.icon=orb.getIcon();
            s.texture=texture(renderer.getTextureLocation(e));
        } else if (e instanceof AbstractArrow arrow && renderer instanceof ArrowRenderer) {
            s.kind=Kind.ARROW;
            s.shake=arrow.shakeTime;
            s.texture=texture(renderer.getTextureLocation(e));
        } else if (e instanceof Boat boat && renderer instanceof BoatRenderer boats) {
            var resource=boats.getModelWithLocation(boat);
            s.texture=texture(resource.getFirst());
            model=resource.getSecond();
            s.kind=Kind.BOAT;
            s.hurt=boat.getHurtTime();
            s.damage=Math.max(0,boat.getDamage()-s.tick)*boat.getHurtDir();
            s.bubble=boat.getBubbleAngle(s.tick);
            s.leftStroke=boat.getRowingTime(0,s.tick);
            s.rightStroke=boat.getRowingTime(1,s.tick);
            s.waterPatch=!boat.isUnderWater() && model instanceof WaterPatchModel patch
                    ? models.part(patch.waterPatch()) : null;
        } else if (e instanceof AbstractMinecart cart && renderer instanceof MinecartRenderer<?> carts) {
            var display=s.display;
            display.block=figures.block(cart.getDisplayBlockState());
            if (display.block!=null) {
                display.fuse=cart instanceof MinecartTNT tnt ? tnt.getFuse() : -1;
                display.offset=cart.getDisplayOffset();
                s.kind=Kind.MINECART;
                model=carts.model;
                s.texture=texture(renderer.getTextureLocation(e));
                cart(s,cart);
            }
        } else if (e instanceof LivingEntity living && renderer instanceof LivingEntityRenderer<?,?> r
                && LivingVariants.supports(living,r) && Models.supports(r.getModel())
                && r.getModel().getClass().getPackageName().startsWith("net.minecraft.client.model")) {
            model=r.getModel();
            s.kind=Kind.LIVING;
            if (leashHolder==null && e instanceof Leashable leash) leashHolder=leash.getLeashHolder();
            if (leashHolder!=null) {
                var holder=leashHolder;
                var to=holder.getRopeHoldPosition(s.tick);
                var from=e.getPosition(s.tick);
                var attachment=e.getLeashOffset(s.tick);
                var rope=s.tether;
                rope.attached=true;
                rope.bodyYaw=e.getPreciseBodyRotation(s.tick);
                rope.offsetX=attachment.x;
                rope.offsetY=attachment.y;
                rope.offsetZ=attachment.z;
                rope.holderX=to.x-from.x;
                rope.holderY=to.y-from.y;
                rope.holderZ=to.z-from.z;
                rope.holderLight=game.getEntityRenderDispatcher().getPackedLightCoords(holder,s.tick);
            }
        }
        coverage.route(renderer.getClass(),s.kind!=Kind.EXTENSION);
    }

    private void frame(ItemFrame frame,State s) {
        frameStack=frame.getItem();
        // Map contents include decorations and their own renderer hooks.
        if (frameStack.getItem() instanceof MapItem || MapItem.getSavedData(frameStack,level)!=null) return;
        Display display=s.display;
        display.glow=frame.getType()==EntityType.GLOW_ITEM_FRAME;
        display.block=s.hidden ? null : figures.frame(display.glow);
        if (!s.hidden && display.block==null) return;
        display.turn=frame.getRotation();
        display.occupied=!frameStack.isEmpty();
        var side=frame.getDirection();
        display.stepX=side.getStepX();
        display.stepY=side.getStepY();
        display.stepZ=side.getStepZ();
        display.pitch=frame.getXRot();
        display.yaw=frame.getYRot();
        s.kind=Kind.FRAME;
    }

    @Override public Framed frameItem(State s,Matrix4f transform) {
        setPose(transform);
        boolean accepted=events.framed((ItemFrame)entity,(ItemFrameRenderer<?>)renderer,pose,output,s.light);
        if (!pose.clear()) throw new IllegalStateException("Unbalanced framed item callback");
        if (!accepted || frameStack.isEmpty()) return Framed.SKIP;
        transform.set(pose.last().pose());
        frameModel=game.getItemRenderer().getModel(frameStack,level,null,entity.getId());
        return items.fixed(frameStack,frameModel,s.item) ? Framed.ITEM : Framed.CUSTOM;
    }

    @Override public void frameExtension(State s,Matrix4fc transform,int light) {
        setPose(transform);
        NativeObjects.item(game, frameStack, frameModel, pose, output, light);
    }

    private void art(Painting painting,State s) {
        var manager=game.getPaintingTextures();
        var variant=painting.getVariant().value();
        if (back==null) {
            var frame=manager.getBackSprite();
            back=Assets.sprite(frame,texture(frame.atlasLocation()));
        }
        var art=s.art;
        art.front=paintings.get(variant);
        if (art.front==null) {
            var sprite=manager.get(variant);
            if (sprite==null || !sprite.atlasLocation().equals(manager.getBackSprite().atlasLocation())) return;
            art.front=Assets.sprite(sprite,back.texture());
            paintings.put(variant,art.front);
        }
        art.back=back;
        art.width=variant.width();
        art.height=variant.height();
        art.x=painting.getX();
        art.y=painting.getY();
        art.z=painting.getZ();
        art.stepX=-painting.getDirection().getStepZ();
        art.stepZ=painting.getDirection().getStepX();
        s.kind=Kind.PAINTING;
    }

    @Override public int lightAt(int x,int y,int z) {
        return PackedLight.read(level,block.set(x,y,z));
    }

    private static void cart(State s, AbstractMinecart cart) {
        s.hurt=cart.getHurtTime();
        s.damage=Math.max(0,cart.getDamage()-s.tick)*cart.getHurtDir();
        s.cartX=s.cartY=s.cartZ=0;
        s.cartPitch=s.pitch;
        s.cartYaw=s.yaw;
        var pos=cart.getPos(s.x,s.y,s.z);
        if (pos==null) return;
        var a=cart.getPosOffs(s.x,s.y,s.z,.3f);
        var b=cart.getPosOffs(s.x,s.y,s.z,-.3f);
        if (a==null) a=pos;
        if (b==null) b=pos;
        s.cartX=(float)(pos.x-s.x); s.cartZ=(float)(pos.z-s.z); s.cartY=(float)((a.y+b.y)*.5-s.y);
        var slope=b.subtract(a);
        if (slope.lengthSqr()>1e-12) {
            s.cartYaw=(float)Math.toDegrees(Math.atan2(slope.z,slope.x));
            s.cartPitch=(float)Math.atan(slope.normalize().y)*73;
        }
    }

    private void setPose(Matrix4fc matrix) {
        if (!pose.clear()) throw new IllegalStateException("Entity callback left a pose on the stack");
        pose.setIdentity();
        pose.mulPose(temp.set(matrix));
    }

    @Override public boolean beginLiving(State s, Matrix4f base) {
        if (entity instanceof AbstractClientPlayer p && model instanceof PlayerModel<?> player) LivingData.player(p,player);
        else LivingVariants.before((LivingEntity)entity,model,s);
        setPose(base);
        boolean ok=events.pre((LivingEntity)entity,(LivingEntityRenderer)renderer,s,pose,output);
        if (ok) {
            base.set(pose.last().pose());
            s.rig=models.rig(model);
            BipedData.read((LivingEntity)entity,model,renderer.getClass(),s);
            LivingData.read((LivingEntity)entity,(LivingEntityRenderer<?,?>)renderer,s);
            LivingVariants.read((LivingEntity)entity,(LivingEntityRenderer<?,?>)renderer,model,s);
            s.texture=texture(renderer.getTextureLocation(entity));
        }
        return ok;
    }

    @Override public boolean canHideBody() {
        return policy==VisibilityRules.STANDARD && !entity.noCulling && !entity.hasCustomName()
                && !entity.isPassenger() && !entity.isVehicle() && entity!=game.crosshairPickEntity;
    }

    static boolean boundedRig(Rig rig, Class<?> type, Class<?> renderer, Class<?> model) {
        // Models resolves every other rig from one exact class. These rigs also back layer meshes.
        return switch (rig) {
            case QUADRUPED -> type==Cow.class && renderer==CowRenderer.class && model==CowModel.class
                    || type==Pig.class && renderer==PigRenderer.class && model==PigModel.class;
            case CHICKEN -> type==Chicken.class && renderer==ChickenRenderer.class;
            case SHEEP -> type==Sheep.class && renderer==SheepRenderer.class && model==SheepModel.class;
            case GOLEM -> type==IronGolem.class && renderer==IronGolemRenderer.class;
            case CREEPER -> type==Creeper.class && renderer==CreeperRenderer.class;
            case COD -> type==Cod.class && renderer==CodRenderer.class;
            case SALMON -> type==Salmon.class && renderer==SalmonRenderer.class;
            case SQUID -> type==Squid.class && renderer==SquidRenderer.class;
            default -> false;
        };
    }

    @Override public Model boundedBody(State s) {
        if (!boundedRig(s.rig,entity.getClass(),renderer.getClass(),model.getClass()) || StageDelivery.observesLiving()
                || !layers.bounded((LivingEntity)entity,(LivingEntityRenderer)renderer,s)) return null;
        model.attackTime=s.attack;
        model.riding=s.sitting;
        model.young=s.young;
        return models.sample(model);
    }

    @Override public Model boundedLayer() { return layers.bound; }

    @Override public boolean finishHidden(State s) {
        return events.finishHidden((LivingEntity)entity,(LivingEntityRenderer)renderer,s,pose,output);
    }

    @Override public Model animate(State s, Motion m) {
        if (s.kind==Kind.LIVING) {
            model.attackTime=s.attack;
            model.riding=s.sitting;
            model.young=s.young;
            animations.route(model.getClass(),m.rig!=Rig.CUSTOM);
            if (m.rig!=Rig.CUSTOM) return models.posed(model,m);
            model.prepareMobModel(entity,m.walk,m.stride,s.tick);
            model.setupAnim(entity,m.walk,m.stride,m.bob,m.head,m.pitch);
        } else {
            boolean owned = models.vehicle(model,m,s.kind==Kind.BOAT);
            animations.route(model.getClass(),owned);
            if (!owned) model.setupAnim(entity,s.kind==Kind.BOAT ? s.tick : 0,0,s.kind==Kind.BOAT ? -.1f : 0,0,0);
        }
        return models.sample(model);
    }

    @Override public void layers(State s, Motion m, Matrix4fc transform, Layers sink) {
        layers.visit((LivingEntity)entity,(LivingEntityRenderer)renderer,output,s,m,transform,sink);
    }

    @Override public void extension(State s, Matrix4fc base) {
        setPose(base);
        NativeObjects.entity(renderer, entity, s.yaw, s.tick, pose, output, s.light);
    }

    @Override public void name(State s, Matrix4fc base) {
        if (s.kind!=Kind.LIVING) setPose(base);
        events.name(entity,renderer,s,pose,output);
    }

    @Override public void endLiving(State s, boolean accepted) {
        events.post((LivingEntity)entity,(LivingEntityRenderer)renderer,s,pose,output,accepted);
    }

    @Override public void effects(State s,boolean near) {
        s.flames=entity.displayFireAnimation();
        if (s.flames) {
            if (fire0==null) {
                int atlas=texture(InventoryMenu.BLOCK_ATLAS);
                fire0=Assets.sprite(ModelBakery.FIRE_0.sprite(),atlas);
                fire1=Assets.sprite(ModelBakery.FIRE_1.sprite(),atlas);
            }
            s.fire0=fire0;
            s.fire1=fire1;
        }
        s.shadowRadius=0;
        if (!near || !game.options.entityShadows().get()
                || !game.getEntityRenderDispatcher().shouldRenderShadow || entity.isInvisible()) return;
        var access=(EntityAccess)renderer;
        if ((renderer.getClass()==SlimeRenderer.class || renderer.getClass()==MagmaCubeRenderer.class)
                && entity instanceof Slime slime) {
            s.shadowRadius=.25f*slime.getSize()*slime.getScale()*slime.getAgeScale();
        } else s.shadowRadius=access.host$radius(entity);
        if (s.shadowRadius<=0) return;
        s.shadowStrength=access.host$shadow();
        if (shadowTexture==0) shadowTexture=texture(SHADOW);
        s.shadowTexture=shadowTexture;
        // A mod may have replaced a client chunk while rendering the previous object.
        shadowColumn=null;
    }

    @Override public boolean shadow(int x,int y,int z,Surface out) {
        int cx=x>>4, cz=z>>4;
        if (shadowColumn==null || cx!=shadowX || cz!=shadowZ) {
            shadowColumn=level.getChunk(cx,cz);
            shadowX=cx;
            shadowZ=cz;
        }
        var state=shadowColumn.getBlockState(block.set(x,y-1,z));
        if (state.getRenderShape()==RenderShape.INVISIBLE) return false;
        int raw=level.getMaxLocalRawBrightness(block.setY(y));
        if (raw<=3 || !state.isCollisionShapeFullBlock(shadowColumn,block.setY(y-1))) return false;
        var shape=state.getShape(shadowColumn,block);
        if (shape.isEmpty()) return false;
        var box=shape.bounds();
        out.x0=(float)box.minX; out.x1=(float)box.maxX;
        out.z0=(float)box.minZ; out.z1=(float)box.maxZ;
        out.y=(float)box.minY;
        out.brightness=LightTexture.getBrightness(level.dimensionType(),raw);
        return true;
    }
}

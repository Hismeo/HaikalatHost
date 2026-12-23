package com.haikalat.host.minecraft.entity;

import com.haikalat.host.minecraft.model.TextureKeys;
import com.haikalat.host.minecraft.model.Assets;
import com.haikalat.host.diagnostics.DrawCoverage;
import com.haikalat.host.minecraft.model.Items;
import com.haikalat.host.minecraft.model.BlockFigures;
import com.haikalat.host.minecraft.model.Models;
import com.haikalat.host.minecraft.model.VillageTextures;
import net.minecraft.client.model.VillagerModel;
import net.minecraft.world.entity.npc.Villager;
import com.haikalat.host.renderer.api.asset.ItemMesh;
import com.haikalat.host.renderer.api.asset.Model;
import net.minecraft.client.model.PigModel;
import net.minecraft.client.model.SheepFurModel;
import net.minecraft.world.entity.Crackiness;
import net.minecraft.world.entity.animal.Pig;
import com.haikalat.host.renderer.api.input.EntityBatch.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.IronGolemModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Saddleable;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemDisplayContext;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import org.joml.Matrix4fc;

@SuppressWarnings({"rawtypes","unchecked"})
final class EntityLayers {
    private static final ResourceLocation WOOL=ResourceLocation.withDefaultNamespace("textures/entity/sheep/sheep_fur.png");
    private static final ResourceLocation LOW=cracks("low"), MEDIUM=cracks("medium"), HIGH=cracks("high");
    private static ResourceLocation cracks(String grade) {
        return ResourceLocation.withDefaultNamespace("textures/entity/iron_golem/iron_golem_crackiness_"+grade+".png");
    }

    private static final EquipmentSlot[] ARMOR={EquipmentSlot.CHEST,EquipmentSlot.LEGS,EquipmentSlot.FEET,EquipmentSlot.HEAD};
    private final Models models;
    private final Items items;
    private final BlockFigures figures;
    private final Minecraft game;
    private final TextureKeys textures;
    private final ItemMesh left=new ItemMesh(), right=new ItemMesh();
    private final NativeObjects extensions = new NativeObjects();

    private final DrawCoverage.Category coverage, animations;
    private final Wings glider=new Wings();
    private final VillageTextures village;
    Model bound;

    EntityLayers(Minecraft game, TextureKeys textures,Models models,Items items,BlockFigures figures,DrawCoverage.Category coverage,DrawCoverage.Category animations) {
        this.animations=animations;
        this.figures=figures;
        this.village=new VillageTextures(game,textures);
        this.coverage=coverage;
        this.game = game;
        this.textures = textures;
        this.models=models;
        this.items=items;
    }

    /** Only exact built-in layers with no draw or one bounded model can skip the pose.
     * Every additional or replaced layer keeps the normal game-layer traversal. */
    boolean bounded(LivingEntity entity, LivingEntityRenderer renderer, State s) {
        bound=null;
        for (int i=0;i<renderer.layers.size();i++) {
            var layer=renderer.layers.get(i);
            Class<?> type=layer.getClass();
            EntityModel extra;
            if (type==SaddleLayer.class && entity instanceof Pig pig) {
                if (!pig.isSaddled()) continue;
                extra=((SaddleLayer)layer).model;
                if (extra.getClass()!=PigModel.class) return false;
            } else if (type==SheepFurLayer.class && entity instanceof Sheep sheep) {
                if (sheep.isSheared()) continue;
                extra=((SheepFurLayer)layer).model;
                if (extra.getClass()!=SheepFurModel.class) return false;
            } else if (type==CreeperPowerLayer.class && entity instanceof Creeper creeper && !creeper.isPowered()) {
                continue;
            } else if (type==IronGolemCrackinessLayer.class && entity instanceof IronGolem golem
                    && golem.getCrackiness()==Crackiness.Level.NONE) {
                continue;
            } else if (type==IronGolemFlowerLayer.class && entity instanceof IronGolem golem && golem.getOfferFlowerTick()==0) {
                continue;
            } else return false;
            if (bound!=null || models.rig(extra)!=s.rig) return false;
            // Match the age group that copyPropertiesTo would select for this particular entity.
            boolean young=extra.young;
            extra.young=s.young;
            try { bound=models.sample(extra); }
            finally { extra.young=young; }
        }
        return true;
    }

    void visit(LivingEntity e,LivingEntityRenderer renderer,MultiBufferSource buffers,State state,Motion m,
               Matrix4fc pose,Layers sink) {
        var parent=renderer.getModel();
        for (int i=0; i<renderer.layers.size(); i++) {
            var layer=(RenderLayer)renderer.layers.get(i);
            boolean handled=layer.getClass().getPackageName().equals("net.minecraft.client.renderer.entity.layers")
                    && builtIn(layer,e,parent,state,m,sink);
            coverage.route(layer.getClass(),handled);
            if (handled) continue;
            sink.beforeExtension();
            try {
                extensions.layer(layer, e, m, pose, buffers, state.light);
            } finally {
                sink.afterExtension();
            }
        }
    }

    //TODO 重复实现问题
    private boolean builtIn(RenderLayer layer,LivingEntity e,EntityModel parent,State state,Motion m,Layers sink) {
        if (state.rig==Rig.GOLEM && e instanceof IronGolem golem && parent instanceof IronGolemModel<?> body) {
            if (layer.getClass()==IronGolemCrackinessLayer.class) {
                if (golem.isInvisible()) return true;
                ResourceLocation image=switch (golem.getCrackiness()) {
                    case NONE -> null;
                    case LOW -> LOW;
                    case MEDIUM -> MEDIUM;
                    case HIGH -> HIGH;
                };
                if (image!=null) sink.material(models.sample(body),texture(image),Layer.OPAQUE,-1);
                return true;
            }
            if (layer.getClass()==IronGolemFlowerLayer.class) {
                if (golem.getOfferFlowerTick()==0) return true;
                var flower=figures.block(Blocks.POPPY.defaultBlockState());
                if (flower==null) return false;
                sink.flower(models.part(body.getFlowerHoldingArm()),flower);
                return true;
            }
        }
        if (layer.getClass()==CarriedBlockLayer.class && e instanceof EnderMan tall) {
            var carried=tall.getCarriedBlock();
            if (carried==null) return true;
            var shape=figures.block(carried);
            if (shape==null) return false;
            sink.carried(shape);
            return true;
        }
        if (layer instanceof CreeperPowerLayer && e instanceof Creeper creeper) return !creeper.isPowered();
        if (layer.getClass()==CrossedArmsItemLayer.class && e.getMainHandItem().isEmpty()) return true;
        if (layer instanceof ItemInHandLayer && parent instanceof HumanoidModel<?> model) return hands(e,model,sink);
        if (layer instanceof HumanoidArmorLayer armor && parent instanceof HumanoidModel model) return armor(e,model,armor,m,sink);
        if (layer instanceof CapeLayer && e instanceof AbstractClientPlayer player && parent instanceof PlayerModel<?> model) {
            cape(player,model,m,sink);
            return true;
        }
        if (layer instanceof EyesLayer eyes && eyes.renderType() instanceof RenderType.CompositeRenderType type) {
            var location=type.state.textureState.cutoutTexture().orElse(null);
            if (location==null) return false;
            sink.material(models.sample(parent),texture(location),Layer.EMISSIVE,-1);
            return true;
        }
        if (layer.getClass()==VillagerProfessionLayer.class && state.rig==Rig.VILLAGER
                && e instanceof Villager local && parent instanceof VillagerModel<?> model) {
            if (!e.isInvisible()) sink.outfit(models.sample(model),models.part(model.getHead()),
                    village.read(local.getVillagerData(),state.young));
            return true;
        }
        if (layer.getClass()==SlimeOuterLayer.class && state.rig==Rig.SLIME) {
            var shell=((SlimeOuterLayer)layer).model;
            if (models.rig(shell)!=Rig.SLIME) return false;
            if (!state.hidden || state.outline!=0) {
                parent.copyPropertiesTo(shell);
                sink.material(models.posed(shell,m),state.texture,Layer.TRANSPARENT,-1);
            }
            return true;
        }
        if (layer instanceof SheepFurLayer wool && e instanceof Sheep sheep) {
            if (!sheep.isSheared() && (!state.hidden || state.outline!=0)) {
                int color=Sheep.getColor(sheep.getColor());
                if (sheep.hasCustomName() && "jeb_".equals(sheep.getName().getString())) {
                    int n=sheep.tickCount/25+sheep.getId();
                    color=FastColor.ARGB32.lerp((sheep.tickCount%25+m.tick)/25f,Sheep.getColor(DyeColor.byId(n&15)),
                            Sheep.getColor(DyeColor.byId((n+1)&15)));
                }
                parent.copyPropertiesTo(wool.model);
                if (m.rig==Rig.SHEEP && models.rig(wool.model)==m.rig) {
                    sink.material(models.posed(wool.model,m),texture(WOOL),Layer.OPAQUE,Assets.rgba(color));
                } else {
                    wool.model.prepareMobModel(sheep,m.walk,m.stride,m.tick);
                    wool.model.setupAnim(sheep,m.walk,m.stride,m.bob,m.head,m.pitch);
                    sink.material(models.sample(wool.model),texture(WOOL),Layer.OPAQUE,Assets.rgba(color));
                }
            }
            return true;
        }
        if (layer instanceof ElytraLayer wings) {
            var stack=e.getItemBySlot(EquipmentSlot.CHEST);
            if (!wings.shouldRender(stack,e)) return true;
            var source=wings.elytraModel;
            if (source.getClass()!=net.minecraft.client.model.ElytraModel.class) {
                animations.route(source.getClass(),false);
                return false;
            }
            parent.copyPropertiesTo(source);
            var model=models.sample(source);
            boolean known=model.head.length==0 && model.body.length==2;
            animations.route(source.getClass(),known);
            if (!known) return false;
            glider.flying=e.isFallFlying();
            glider.crouching=e.isCrouching();
            glider.player=e instanceof AbstractClientPlayer;
            var velocity=e.getDeltaMovement();
            glider.vertical=velocity.y;
            glider.speedSquared=velocity.lengthSqr();
            var location=wings.getElytraTexture(stack,e);
            if (e instanceof AbstractClientPlayer player) {
                glider.pitch=player.elytraRotX;
                glider.yaw=player.elytraRotY;
                glider.roll=player.elytraRotZ;
                var skin=player.getSkin();
                if (skin.elytraTexture()!=null) location=skin.elytraTexture();
                else if (skin.capeTexture()!=null && player.isModelPartShown(PlayerModelPart.CAPE))
                    location=skin.capeTexture();
            }
            sink.wings(model,glider,texture(location),stack.hasFoil()?texture(ItemRenderer.ENCHANTED_GLINT_ENTITY):0);
            models.publishWings(source,model);
            if (e instanceof AbstractClientPlayer player) {
                var left=model.body[0];
                player.elytraRotX=left.rx;
                player.elytraRotY=left.ry;
                player.elytraRotZ=left.rz;
            }
            return true;
        }
        if (layer instanceof CustomHeadLayer) {
            var stack=e.getItemBySlot(EquipmentSlot.HEAD);
            return stack.isEmpty() || stack.getItem() instanceof ArmorItem armor && armor.getEquipmentSlot()==EquipmentSlot.HEAD;
        }
        if (layer instanceof SaddleLayer saddle && e instanceof Saddleable animal) {
            if (!animal.isSaddled()) return true;
            if (!Models.supports(saddle.model)) return false;
            parent.copyPropertiesTo(saddle.model);
            if (m.rig==Rig.QUADRUPED && models.rig(saddle.model)==m.rig) {
                sink.material(models.posed(saddle.model,m),texture(saddle.textureLocation),Layer.OPAQUE,-1);
                return true;
            }
            saddle.model.prepareMobModel(e,m.walk,m.stride,m.tick);
            saddle.model.setupAnim(e,m.walk,m.stride,m.bob,m.head,m.pitch);
            sink.material(models.sample(saddle.model),texture(saddle.textureLocation),Layer.OPAQUE,-1);
            return true;
        }
        if (layer instanceof ArrowLayer) return e.getArrowCount()==0;
        if (layer instanceof BeeStingerLayer) return e.getStingerCount()==0;
        if (layer instanceof SpinAttackEffectLayer) return !e.isAutoSpinAttack();
        if (layer instanceof ParrotOnShoulderLayer && e instanceof AbstractClientPlayer p)
            return p.getShoulderEntityLeft().isEmpty() && p.getShoulderEntityRight().isEmpty();
        if (layer instanceof Deadmau5EarsLayer) return !"deadmau5".equals(e.getName().getString());
        return false;
    }

    private int texture(ResourceLocation location) { return textures.key(location); }

    private boolean armor(LivingEntity e,HumanoidModel parent,HumanoidArmorLayer layer,Motion m,Layers sink) {
        // A trimmed or custom piece selects the original layer before anything is emitted.
        for (var slot:ARMOR) {
            var stack=e.getItemBySlot(slot);
            if (stack.has(DataComponents.TRIM) || stack.getItem() instanceof ArmorItem
                    && !stack.getItem().getClass().getPackageName().startsWith("net.minecraft.")) return false;
        }
        for (var slot:ARMOR) {
            var stack=e.getItemBySlot(slot);
            if (!(stack.getItem() instanceof ArmorItem armor) || armor.getEquipmentSlot()!=slot) continue;
            boolean inner=slot==EquipmentSlot.LEGS;
            HumanoidModel model=inner?layer.innerModel:layer.outerModel;
            parent.copyPropertiesTo(model);
            model.setAllVisible(false);
            switch(slot) {
                case HEAD -> model.head.visible=model.hat.visible=true;
                case CHEST -> model.body.visible=model.rightArm.visible=model.leftArm.visible=true;
                case LEGS -> model.body.visible=model.rightLeg.visible=model.leftLeg.visible=true;
                case FEET -> model.rightLeg.visible=model.leftLeg.visible=true;
                default -> throw new IllegalStateException();
            }
            var material=armor.getMaterial().value();
            var extension=IClientItemExtensions.of(stack);
            extension.setupModelAnimations(e,stack,slot,model,m.walk,m.stride,m.tick,m.bob,m.head,m.pitch);
            int dye=extension.getDefaultDyeColor(stack);
            var geometry=models.sample(model);
            for (int i=0; i<material.layers().size(); i++) {
                var surface=material.layers().get(i);
                int color=extension.getArmorLayerTintColor(stack,e,surface,i,dye);
                if (color==0) continue;
                int texture=texture(ClientHooks.getArmorTexture(e,stack,surface,inner,slot));
                sink.material(geometry,texture,Layer.ARMOR,Assets.rgba(color));
            }
            if (stack.hasFoil()) sink.material(geometry,texture(ItemRenderer.ENCHANTED_GLINT_ENTITY),Layer.GLINT,-1);
        }
        return true;
    }

    private boolean hands(LivingEntity e,HumanoidModel<?> model,Layers sink) {
        var a=e.getMainArm()==HumanoidArm.RIGHT?e.getMainHandItem():e.getOffhandItem();
        var b=e.getMainArm()==HumanoidArm.RIGHT?e.getOffhandItem():e.getMainHandItem();
        if (a.isEmpty() && b.isEmpty()) return true;
        if (!items.read(a,e,e.getId(),ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,false,right)
                || !items.read(b,e,e.getId()+1,ItemDisplayContext.THIRD_PERSON_LEFT_HAND,true,left)) return false;
        float grip=0;
        if (model instanceof net.minecraft.client.model.SkeletonModel<?>) grip=1/16f;
        else if (model instanceof PlayerModel<?> && e instanceof AbstractClientPlayer player
                && player.getSkin().model()==net.minecraft.client.resources.PlayerSkin.Model.SLIM) grip=.5f/16;
        if (right.size()>0) sink.hand(models.part(model.rightArm),right,false,grip);
        if (left.size()>0) sink.hand(models.part(model.leftArm),left,true,grip);
        return true;
    }

    private void cape(AbstractClientPlayer p,PlayerModel<?> model,Motion m,Layers sink) {
        var skin=p.getSkin();
        if (skin.capeTexture()==null || !p.isModelPartShown(PlayerModelPart.CAPE) || p.isInvisible()
                || p.getItemBySlot(EquipmentSlot.CHEST).is(net.minecraft.world.item.Items.ELYTRA)) return;
        double x=Mth.lerp(m.tick,p.xCloakO-p.xo,p.xCloak-p.getX());
        double y=Mth.lerp(m.tick,p.yCloakO-p.yo,p.yCloak-p.getY());
        double z=Mth.lerp(m.tick,p.zCloakO-p.zo,p.zCloak-p.getZ());
        double sin=Math.sin(Math.toRadians(m.body)), cos=-Math.cos(Math.toRadians(m.body));
        float lift=Math.clamp((float)y*10,-6,32)+Mth.sin(Mth.lerp(m.tick,p.walkDistO,p.walkDist)*6)
                *32*Mth.lerp(m.tick,p.oBob,p.bob)+(p.isCrouching()?25:0);
        sink.cape(models.part(model.cloak),texture(skin.capeTexture()),lift,
                Math.clamp((float)(x*sin+z*cos)*100,0,150),Math.clamp((float)(x*cos-z*sin)*100,-20,20));
    }
}

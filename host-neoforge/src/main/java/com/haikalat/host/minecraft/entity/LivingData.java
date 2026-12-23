package com.haikalat.host.minecraft.entity;

import com.haikalat.host.minecraft.access.LivingAccess;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import net.minecraft.client.model.HumanoidModel.ArmPose;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.core.Rotations;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.animal.Squid;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.joml.Vector3f;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.entity.monster.CaveSpider;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.CrossbowItem;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;

//TODO 重复实现问题
final class LivingData {
    static void read(LivingEntity e, LivingEntityRenderer<?,?> renderer, State s) {
        var access=(LivingAccess)renderer;
        float t=s.tick;
        if (s.rig==Rig.CREEPER) {
            if (e instanceof Creeper creeper) s.swelling=creeper.getSwelling(t);
            else s.rig=Rig.CUSTOM;
        } else if (s.rig==Rig.SLIME || s.rig==Rig.MAGMA) {
            if (e instanceof Slime slime) {
                s.size=slime.getSize();
                s.squish0=slime.oSquish;
                s.squish=slime.squish;
            } else s.rig=Rig.CUSTOM;
        } else if (s.rig==Rig.SQUID) {
            if (e instanceof Squid squid) {
                s.tentacle0=squid.oldTentacleAngle;
                s.tentacle=squid.tentacleAngle;
                s.tilt0=squid.xBodyRotO;
                s.tilt=squid.xBodyRot;
                s.roll0=squid.zBodyRotO;
                s.roll=squid.zBodyRot;
            } else s.rig=Rig.CUSTOM;
        } else if (s.rig==Rig.SPIDER) {
            if (e instanceof Spider) s.caveSpider=e instanceof CaveSpider;
            else s.rig=Rig.CUSTOM;
        } else if (s.rig==Rig.VILLAGER) {
            if (e instanceof AbstractVillager villager) {
                s.ageScale=e.getAgeScale();
                s.unhappy=villager.getUnhappyCounter()>0;
            } else s.rig=Rig.CUSTOM;
        } else if (s.rig==Rig.STAND) {
            if (e instanceof ArmorStand stand) {
                var joints=s.angles;
                angles(stand.getHeadPose(),joints.head);
                angles(stand.getBodyPose(),joints.body);
                angles(stand.getRightArmPose(),joints.rightArm);
                angles(stand.getLeftArmPose(),joints.leftArm);
                angles(stand.getRightLegPose(),joints.rightLeg);
                angles(stand.getLeftLegPose(),joints.leftLeg);
                s.arms=stand.isShowArms();
                s.plate=!stand.isNoBasePlate();
                s.sinceHit=stand.level().getGameTime()-stand.lastHit;
            } else s.rig=Rig.CUSTOM;
        } else if (s.rig==Rig.CHICKEN) {
            if (e instanceof Chicken bird) {
                s.flap0=bird.oFlap;
                s.flap=bird.flap;
                s.speed0=bird.oFlapSpeed;
                s.speed=bird.flapSpeed;
            } else s.rig=Rig.CUSTOM;
        } else if (s.rig==Rig.SHEEP) {
            if (e instanceof Sheep sheep) {
                s.grazing=sheep.getHeadEatPositionScale(t);
                s.grazingPitch=sheep.getHeadEatAngleScale(t);
            } else s.rig=Rig.CUSTOM;
        }
        s.player=e instanceof AbstractClientPlayer;
        s.scale=e.getScale();
        s.textureScale=s.player?.9375f:1;
        s.body0=e.yBodyRotO; s.body=e.yBodyRot;
        s.head0=e.yHeadRotO; s.head=e.yHeadRot;
        s.young=e.isBaby();
        s.alive=e.isAlive();
        s.attack=e.getAttackAnim(t);
        if (s.rig==Rig.CUSTOM) s.bob=access.host$bob(e,t);
        s.sitting=e.isPassenger() && e.getVehicle()!=null && e.getVehicle().shouldRiderSit();
        s.rider=false;
        if (s.sitting && e.getVehicle() instanceof LivingEntity vehicle) {
            s.rider=true;
            s.vehicle0=vehicle.yBodyRotO; s.vehicle=vehicle.yBodyRot;
        }
        s.walk=e.walkAnimation.position(t);
        s.stride=e.walkAnimation.speed(t);
        s.death=e.deathTime;
        s.flip=s.rig==Rig.CUSTOM ? access.host$flip(e) : s.rig==Rig.SPIDER ? 180 : 90;
        s.shaking=switch (s.rig) {
            case CUSTOM -> access.host$shaking(e);
            case ZOMBIE -> e.isFullyFrozen() || ((Zombie)e).isUnderWaterConverting();
            case SKELETON -> ((AbstractSkeleton)e).isShaking();
            default -> e.isFullyFrozen();
        };
        s.spinning=e.isAutoSpinAttack();
        s.injured=e.hurtTime>0 || e.deathTime>0;
        s.whiten=s.rig==Rig.CUSTOM ? access.host$whiten(e,t) : 0;
        s.upsideDown=LivingEntityRenderer.isEntityUpsideDown(e);
        s.sleeping=e.hasPose(Pose.SLEEPING);
        s.bedX=s.bedZ=0;
        s.bedAngle=s.body;
        if (s.sleeping) {
            var dir=e.getBedOrientation();
            if (dir!=null) {
                float offset=e.getEyeHeight(Pose.STANDING)-.1f;
                s.bedX=-dir.getStepX()*offset;
                s.bedZ=-dir.getStepZ()*offset;
                s.bedAngle=switch(dir) { case SOUTH -> 90; case EAST -> 180; case NORTH -> 270; default -> 0; };
            }
        }
        s.flight=s.flightYaw=s.swim=0;
        if (s.player && e.isFallFlying()) {
            float time=e.getFallFlyingTicks()+t;
            s.flight=Math.min(1,time*time*.01f);
            var velocity=e.getDeltaMovement();
            var look=e.getViewVector(t);
            double d=velocity.horizontalDistanceSqr()*look.horizontalDistanceSqr();
            if (d>0) {
                double cosine=(velocity.x*look.x+velocity.z*look.z)/Math.sqrt(d);
                s.flightYaw=(float)(Math.signum(velocity.x*look.z-velocity.z*look.x)*Math.acos(Math.clamp(cosine,-1,1)));
            }
        } else if (s.player && e.isVisuallySwimming()) s.swim=e.getSwimAmount(t);
    }

    private static void angles(Rotations input, Vector3f out) {
        out.set(input.getX(),input.getY(),input.getZ());
    }

    static void player(AbstractClientPlayer p, PlayerModel<?> model) {
        model.setAllVisible(!p.isSpectator());
        if (p.isSpectator()) {
            model.head.visible=model.hat.visible=true;
            return;
        }
        model.crouching=p.isCrouching();
        model.hat.visible=p.isModelPartShown(PlayerModelPart.HAT);
        model.jacket.visible=p.isModelPartShown(PlayerModelPart.JACKET);
        model.leftSleeve.visible=p.isModelPartShown(PlayerModelPart.LEFT_SLEEVE);
        model.rightSleeve.visible=p.isModelPartShown(PlayerModelPart.RIGHT_SLEEVE);
        model.leftPants.visible=p.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG);
        model.rightPants.visible=p.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG);
        var main=arm(p,InteractionHand.MAIN_HAND);
        var off=main.isTwoHanded() ? (p.getOffhandItem().isEmpty()?ArmPose.EMPTY:ArmPose.ITEM)
                :arm(p,InteractionHand.OFF_HAND);
        model.leftArmPose=p.getMainArm()==HumanoidArm.LEFT?main:off;
        model.rightArmPose=p.getMainArm()==HumanoidArm.RIGHT?main:off;
    }

    private static ArmPose arm(AbstractClientPlayer p, InteractionHand hand) {
        var stack=p.getItemInHand(hand);
        if (stack.isEmpty()) return ArmPose.EMPTY;
        if (hand==p.getUsedItemHand() && p.getUseItemRemainingTicks()>0) {
            var pose=switch(stack.getUseAnimation()) {
                case BLOCK -> ArmPose.BLOCK;
                case BOW -> ArmPose.BOW_AND_ARROW;
                case SPEAR -> ArmPose.THROW_SPEAR;
                case CROSSBOW -> ArmPose.CROSSBOW_CHARGE;
                case SPYGLASS -> ArmPose.SPYGLASS;
                case TOOT_HORN -> ArmPose.TOOT_HORN;
                case BRUSH -> ArmPose.BRUSH;
                default -> null;
            };
            if (pose!=null) return pose;
        } else if (!p.swinging && stack.getItem() instanceof CrossbowItem && CrossbowItem.isCharged(stack)) {
            return ArmPose.CROSSBOW_HOLD;
        }
        var custom=IClientItemExtensions.of(stack).getArmPose(p,hand,stack);
        return custom==null?ArmPose.ITEM:custom;
    }

    private LivingData() {}
}

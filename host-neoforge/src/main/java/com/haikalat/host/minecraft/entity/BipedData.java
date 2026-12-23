package com.haikalat.host.minecraft.entity;

import com.haikalat.host.renderer.api.input.Biped.Arm;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.HumanoidModel.ArmPose;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.SkeletonRenderer;
import net.minecraft.client.renderer.entity.ZombieRenderer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.Items;

/** Read the model after RenderLivingEvent.Pre, since a listener may change an arm pose. */
//TODO SOOO FUCKING
final class BipedData {
    static void read(LivingEntity entity, EntityModel<?> model, Class<?> renderer, State s) {
        if (s.rig != Rig.PLAYER && s.rig != Rig.SKELETON && s.rig != Rig.ZOMBIE && s.rig != Rig.ENDERMAN) return;
        if (!(model instanceof HumanoidModel<?> human) || !capture(entity,human,renderer,s)) s.rig=Rig.CUSTOM;
    }

    private static boolean capture(LivingEntity e, HumanoidModel<?> model, Class<?> renderer, State s) {
        var out = s.biped;
        out.rightMain = e.getMainArm() == HumanoidArm.RIGHT;
        out.hasBow = false;
        out.aggressive = false;
        if (s.rig == Rig.SKELETON) {
            if (!(e instanceof AbstractSkeleton mob) || renderer != SkeletonRenderer.class) return false;
            out.aggressive = mob.isAggressive();
            out.hasBow = mob.getMainHandItem().is(Items.BOW);
            boolean aim = out.aggressive && out.hasBow;
            model.rightArmPose = aim && out.rightMain ? ArmPose.BOW_AND_ARROW : ArmPose.EMPTY;
            model.leftArmPose = aim && !out.rightMain ? ArmPose.BOW_AND_ARROW : ArmPose.EMPTY;
        } else if (s.rig == Rig.ZOMBIE) {
            if (!(e instanceof Zombie mob) || renderer != ZombieRenderer.class) return false;
            out.aggressive = mob.isAggressive();
        } else if (s.rig==Rig.ENDERMAN) {
            if (!(e instanceof net.minecraft.world.entity.monster.EnderMan)
                    || renderer!=net.minecraft.client.renderer.entity.EndermanRenderer.class) return false;
        } else if (!(e instanceof AbstractClientPlayer) || renderer != PlayerRenderer.class) return false;
        out.right = arm(model.rightArmPose);
        out.left = arm(model.leftArmPose);
        if (out.right == null || out.left == null) return false;
        out.twoHandOff = (out.rightMain ? model.leftArmPose : model.rightArmPose).isTwoHanded();
        out.using = e.isUsingItem();
        out.useRight = out.rightMain == (e.getUsedItemHand() == InteractionHand.MAIN_HAND);
        out.attackRight = out.rightMain == (e.swingingArm == InteractionHand.MAIN_HAND);
        out.crouched = model.crouching;
        out.crouchView = e.isCrouching();
        out.gliding = e.getFallFlyingTicks() > 4;
        out.speedSquared = out.gliding ? (float)e.getDeltaMovement().lengthSqr() : 0;
        out.swimming = e.isVisuallySwimming();
        out.swimAmount = model.swimAmount = e.getSwimAmount(s.tick);
        out.previousPitch = model.head.xRot;
        out.chestArmor = s.rig == Rig.PLAYER && !e.getItemBySlot(EquipmentSlot.CHEST).isEmpty();
        out.charge = 0;
        if (out.left == Arm.CHARGE || out.right == Arm.CHARGE) {
            float duration = CrossbowItem.getChargeDuration(e.getUseItem(),e);
            if (duration <= 0) return false;
            out.charge = Math.clamp((float)e.getTicksUsingItem(),0,duration)/duration;
        }
        return true;
    }

    private static Arm arm(ArmPose pose) {
        return switch (pose) {
            case EMPTY -> Arm.EMPTY;
            case ITEM -> Arm.ITEM;
            case BLOCK -> Arm.BLOCK;
            case BOW_AND_ARROW -> Arm.BOW;
            case THROW_SPEAR -> Arm.SPEAR;
            case CROSSBOW_CHARGE -> Arm.CHARGE;
            case CROSSBOW_HOLD -> Arm.AIM;
            case SPYGLASS -> Arm.SPYGLASS;
            case TOOT_HORN -> Arm.HORN;
            case BRUSH -> Arm.BRUSH;
            default -> null; // NeoForge arm transforms require the original model.
        };
    }

    private BipedData() {}
}

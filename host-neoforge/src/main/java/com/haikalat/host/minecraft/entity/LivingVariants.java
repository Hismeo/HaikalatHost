package com.haikalat.host.minecraft.entity;

import com.haikalat.host.minecraft.model.Assets;
import com.haikalat.host.renderer.api.input.EntityBatch.Adjustment;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import net.minecraft.client.model.BlazeModel;
import net.minecraft.client.model.BreezeModel;
import net.minecraft.client.model.EndermanModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.WitchModel;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.util.FastColor;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.*;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/** Gather the small set of per-renderer inputs that are independent of a model's
 * joint layout. A borrowed animation can still use Host's full body transform. */
//TODO 重复实现问题
final class LivingVariants {
    static boolean supports(LivingEntity e,LivingEntityRenderer<?,?> renderer) {
        // Preserve renderers that select multiple models or draw a second world-space object.
        if (renderer instanceof PufferfishRenderer || renderer instanceof TropicalFishRenderer) return false;
        if (renderer instanceof IllusionerRenderer && e.isInvisible()) return false;
        return !(e instanceof Guardian guardian) || guardian.getActiveAttackTarget()==null;
    }

    static void before(LivingEntity e,EntityModel<?> model,State s) {
        // These values are visible to RenderLivingEvent.Pre.
        if (model instanceof EndermanModel<?> tall && e instanceof EnderMan mob) {
            tall.carrying=mob.getCarriedBlock()!=null;
            tall.creepy=mob.isCreepy();
        } else if (model instanceof WitchModel<?> witch) {
            witch.setHoldingItem(!e.getMainHandItem().isEmpty());
        } else if (model instanceof BreezeModel<?> wind) {
            wind.head().visible=wind.rods().visible=true;
            wind.eyes().visible=wind.wind().visible=false;
        } else if (e instanceof Wolf wolf && wolf.isWet()) {
            float shade=wolf.getWetShade(s.tick);
            s.bodyTint=Assets.rgba(FastColor.ARGB32.colorFromFloat(1,shade,shade,shade));
        }
    }

    static void read(LivingEntity e,LivingEntityRenderer<?,?> renderer,EntityModel<?> model,State s) {
        if (s.rig==Rig.ENDERMAN && model instanceof EndermanModel<?> tall) {
            s.carrying=tall.carrying;
            s.creepy=tall.creepy;
        } else if (s.rig==Rig.BLAZE && model instanceof BlazeModel<?> fire) {
            // The development remap advances the rods by one radian. Retail advances
            // them by a quarter turn. The baked model exposes the actual spacing.
            float x=fire.root().getChild("part1").getInitialPose().x;
            s.rodStep=Math.abs(x)<.001f ? (float)Math.PI/2 : 1;
        } else if (s.rig==Rig.COD || s.rig==Rig.SALMON) {
            s.beached=!e.isInWater();
        } else if (s.rig==Rig.GOLEM) {
            if (e instanceof IronGolem golem) {
                s.strikeTicks=golem.getAttackAnimationTick();
                s.flowerTicks=golem.getOfferFlowerTick();
                s.rocking=e.walkAnimation.speed()>=.01;
            } else s.rig=Rig.CUSTOM;
        }
        if (s.rig!=Rig.CUSTOM) return;
        if (e instanceof Cat cat) {
            s.adjustment=Adjustment.CAT;
            s.textureScale=.8f;
            s.lean=cat.getLieDownAmount(s.tick);
            s.besideSleeper=false;
            if (s.lean>0) {
                for (var player:e.level().getEntitiesOfClass(Player.class,new AABB(e.blockPosition()).inflate(2))) {
                    if (player.isSleeping()) {
                        s.besideSleeper=true;
                        break;
                    }
                }
            }
        } else if (e instanceof Drowned mob) {
            s.lean=mob.getSwimAmount(s.tick);
            if (s.lean>0) {
                s.adjustment=Adjustment.DROWNED;
                s.turn=e.getXRot();
            }
        } else if (e instanceof Fox fox && (fox.isPouncing() || fox.isFaceplanted())) {
            s.adjustment=Adjustment.FOX;
            s.turn=-s.pitch;
        } else if (e instanceof Phantom phantom) {
            s.adjustment=Adjustment.PHANTOM;
            s.turn=e.getXRot();
            s.size=phantom.getPhantomSize();
        } else if (e instanceof Panda panda) {
            s.adjustment=Adjustment.PANDA;
            s.turn=e.getXRot();
            s.rollTicks=panda.rollCounter;
            s.sit=panda.getSitAmount(s.tick);
            s.scared=panda.isScared();
            s.lieBack=panda.getLieOnBackAmount(s.tick);
        } else if (e instanceof Shulker shulker) {
            s.adjustment=Adjustment.SHULKER;
            s.attachment.set(shulker.getAttachFace().getOpposite().getRotation());
        } else if (e instanceof WitherBoss boss) {
            s.adjustment=Adjustment.WITHER;
            s.size=boss.getInvulnerableTicks();
        } else if (renderer instanceof AbstractHorseRenderer<?,?> horse) s.textureScale=horse.scale;
        else if (renderer instanceof GiantMobRenderer giant) s.textureScale=giant.scale;
        else if (renderer instanceof HuskRenderer) s.textureScale=1.0625f;
        else if (renderer instanceof PolarBearRenderer || renderer instanceof WitherSkeletonRenderer) s.textureScale=1.2f;
        else if (renderer instanceof ElderGuardianRenderer) s.textureScale=ElderGuardian.ELDER_SIZE_SCALE;
        else if (renderer instanceof StriderRenderer) s.textureScale=e.getAgeScale();
        else if (renderer instanceof IllagerRenderer<?> || renderer instanceof WitchRenderer
                || renderer instanceof WanderingTraderRenderer) s.textureScale=.9375f;
    }

    private LivingVariants() {}
}

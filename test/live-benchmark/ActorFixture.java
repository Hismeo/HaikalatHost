package com.haikalat.check.performance;

import com.mojang.authlib.GameProfile;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.entity.monster.CaveSpider;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.client.model.HumanoidModel.ArmPose;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.monster.Skeleton;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.client.event.RenderLivingEvent;

/** Client-local actors only exist between the two stage events of a readback frame. */
final class ActorFixture {
    private static final int BASE = -1721100;
    private static final int N = 5;
    private static final long[] poses = new long[N];
    private static int checkpoint, pre, post;

    private static boolean creatures;

    static void begin(boolean animals) {
        creatures=animals;
        pre = post = 0;
        var game = Minecraft.getInstance();
        var level = game.level;
        for (int i=0;i<N;i++) {
            if (level.getEntity(BASE+i) != null) throw new AssertionError("Fixture id in use");
            LivingEntity actor = creatures?creature(level,i):actor(level,i);
            actor.setId(BASE+i);
            actor.moveTo(game.player.getX()+(i-2)*1.62,game.player.getBlockY()-2,
                    game.player.getZ()+5.8,160+i*8,7-i);
            actor.yBodyRot = actor.yBodyRotO = 173;
            if (creatures) {
                actor.hurtTime=(i==1 || i==3) && (checkpoint&1)==0?4:0;
                actor.yBodyRot = actor.yBodyRotO = 154+checkpoint*12;
            } else if (i==3 && checkpoint==3) {
                // Both skeletons share the same skin. Only this one should be tinted.
                actor.hurtTime=4;
            }
            actor.yHeadRot = actor.yHeadRotO = 160+i*9;
            actor.tickCount = 40+i;
            actor.setOnGround(true);
            actor.swingingArm = i==1 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            actor.attackAnim = actor.oAttackAnim = i==1 || i==3 ? .375f : 0;
            actor.walkAnimation.setSpeed(.625f);
            for (int k=0;k<6+i;k++) actor.walkAnimation.update(.625f,1);
            level.addEntity(actor);
        }
    }

    private static LivingEntity creature(ClientLevel level,int i) {
        return switch(i) {
            case 0 -> new Creeper(EntityType.CREEPER,level) {
                @Override public float getSwelling(float tick) {
                    return switch (checkpoint) { case 0 -> 0f; case 1 -> .35f; case 2 -> .65f; default -> .93f; };
                }
            };
            case 1 -> new Spider(EntityType.SPIDER,level);
            case 2 -> new CaveSpider(EntityType.CAVE_SPIDER,level);
            case 3 -> {
                var villager=new Villager(EntityType.VILLAGER,level);
                villager.setBaby((checkpoint&2)!=0);
                var job=checkpoint==1?net.minecraft.world.entity.npc.VillagerProfession.LIBRARIAN
                        :net.minecraft.world.entity.npc.VillagerProfession.FARMER;
                villager.setVillagerData(villager.getVillagerData().setProfession(job).setLevel(3));
                villager.setUnhappyCounter((checkpoint&1)!=0?10:0);
                yield villager;
            }
            default -> new WanderingTrader(EntityType.WANDERING_TRADER,level);
        };
    }

    private static LivingEntity actor(ClientLevel level, int i) {
        if (i == 0 || i == 1) {
            var player = new RemotePlayer(level,new GameProfile(new UUID(0x131dL,0x1910L+i),"Pose"+i));
            if (i==0) {
                player.setItemSlot(EquipmentSlot.CHEST,new ItemStack(Items.ELYTRA));
                player.elytraRotX=.35f;
                player.elytraRotY=.02f;
                player.elytraRotZ=-.63f;
            }
            if (i==1) {
                player.setShiftKeyDown(true);
                player.setPose(Pose.CROUCHING);
                player.setItemSlot(EquipmentSlot.CHEST,new ItemStack(Items.IRON_CHESTPLATE));
                player.setItemSlot(EquipmentSlot.MAINHAND,new ItemStack(Items.IRON_SWORD));
            }
            return player;
        }
        if (i==2) {
            var zombie = new Zombie(level);
            zombie.setAggressive((checkpoint&1)==0);
            zombie.setBaby((checkpoint&2)!=0);
            return zombie;
        }
        var skeleton = new Skeleton(EntityType.SKELETON, level);
        skeleton.setAggressive(true);
        if (i==4) skeleton.setItemSlot(EquipmentSlot.MAINHAND,new ItemStack(Items.BOW));
        return skeleton;
    }

    static void before(RenderLivingEvent.Pre<?,?> event) {
        int i = event.getEntity().getId()-BASE;
        if (i<0 || i>=N) return;
        if ((pre & 1<<i)!=0) throw new AssertionError("Duplicate actor Pre");
        pre |= 1<<i;
        if (i==0 && event.getRenderer().getModel() instanceof PlayerModel<?> player) {
            player.leftArmPose = ArmPose.EMPTY;
            player.rightArmPose = switch (checkpoint) {
                case 0 -> ArmPose.BOW_AND_ARROW;
                case 1 -> ArmPose.CROSSBOW_HOLD;
                case 2 -> ArmPose.BLOCK;
                default -> ArmPose.SPYGLASS;
            };
        }
    }

    static void after(RenderLivingEvent.Post<?,?> event) {
        int i = event.getEntity().getId()-BASE;
        if (i<0 || i>=N) return;
        if ((pre & 1<<i)==0 || (post & 1<<i)!=0) throw new AssertionError("Out-of-order actor Post");
        post |= 1<<i;
        if (creatures) {
            var model=(HierarchicalModel<?>)event.getRenderer().getModel();
            long hash=1;
            for (var part:model.root().getAllParts().toList()) hash=append(hash,part);
            poses[i]=hash;
            return;
        }
        var rig = (HumanoidModel<?>)event.getRenderer().getModel();
        var parts = new ModelPart[]{rig.head,rig.hat,rig.body,rig.leftArm,rig.rightArm,rig.leftLeg,rig.rightLeg};
        long h = 1;
        for (var part : parts) h = append(h,part);
        if (rig instanceof PlayerModel<?> player) {
            h = append(append(append(h,player.leftSleeve),player.rightSleeve),player.jacket);
            h = append(append(h,player.leftPants),player.rightPants);
        }
        if (i==0 && event.getEntity() instanceof RemotePlayer player) {
            h=31*h+Float.floatToRawIntBits(player.elytraRotX);
            h=31*h+Float.floatToRawIntBits(player.elytraRotY);
            h=31*h+Float.floatToRawIntBits(player.elytraRotZ);
        }
        poses[i]=h;
    }

    private static long append(long h, ModelPart p) {
        for (float v : new float[]{p.x,p.y,p.z,p.xRot,p.yRot,p.zRot,p.xScale,p.yScale,p.zScale}) {
            if (!Float.isFinite(v)) throw new AssertionError("Non-finite joint");
            h = 31*h + (v==0 ? 0 : Float.floatToRawIntBits(v));
        }
        return 31*h + (p.visible?1:0);
    }

    static void verify() {
        for (int i=0;i<N;i++) Minecraft.getInstance().level.removeEntity(BASE+i, Entity.RemovalReason.DISCARDED);
        if (pre != (1<<N)-1 || post != pre)
            throw new AssertionError("Incomplete actor observations pre="+pre+" post="+post);
        System.out.println("HOSTPERF "+(creatures?"CREATURE ":"BIPED ")+checkpoint+" "+java.util.Arrays.toString(poses));
        checkpoint++;
    }

    private ActorFixture() {}
}

package com.haikalat.check.performance;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.vehicle.ChestBoat;
import net.minecraft.world.entity.vehicle.Minecart;
import net.minecraft.world.level.block.Blocks;

/** A shallow pool with a dry strip for the empty cart. No actors survive a readback. */
final class VehicleFixture {
    private static final int BASE = -1710200;
    private static int checkpoint;

    static void pool(ServerLevel level, BlockPos anchor) {
        for (int z=4;z<=15;z++) for (int x=-7;x<=7;x++) {
            var p=anchor.offset(x,-2,z);
            boolean water=x>-7 && x<7 && z>5 && z<15;
            level.setBlockAndUpdate(p.below(),Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(p,(water?Blocks.WATER:Blocks.STONE_BRICKS).defaultBlockState());
            for (int y=1;y<=4;y++) level.setBlockAndUpdate(p.above(y),Blocks.AIR.defaultBlockState());
        }
    }

    static void begin() {
        var game=Minecraft.getInstance();
        var level=game.level;
        for (int i=0;i<5;i++) {
            if (level.getEntity(BASE+i)!=null) throw new AssertionError("Fixture id in use");
            Entity actor;
            if (i==4) actor=new Minecart(level,0,0,0);
            else {
                Boat boat = (i&1)==0 ? new Boat(level,0,0,0) {
                    @Override public float getRowingTime(int side, float t) {
                        return side==0 ? .61f+checkpoint*.3f : 1.33f-checkpoint*.15f;
                    }
                    @Override public boolean isUnderWater() { return checkpoint==1; }
                } : new ChestBoat(level,0,0,0);
                boat.setVariant(i<2 ? Boat.Type.OAK : Boat.Type.BAMBOO);
                if (i==3) {
                    boat.setHurtDir(-1);
                    boat.setHurtTime(4);
                    boat.setDamage(9);
                }
                actor=boat;
            }
            actor.setId(BASE+i);
            actor.moveTo(game.player.getX()+(i==4?0:(i%2==0?-2.7:2.7)),
                    game.player.getBlockY()-(i==4?1:1.2),game.player.getZ()+(i==4?5:8+(i/2)*4),
                    13+i*39,0);
            actor.tickCount=100;
            level.addEntity(actor);
        }
    }

    static void verify() {
        for (int i=0;i<5;i++) Minecraft.getInstance().level.removeEntity(BASE+i, Entity.RemovalReason.DISCARDED);
        System.out.println("HOSTPERF VEHICLES "+checkpoint++);
    }

    private VehicleFixture() {}
}

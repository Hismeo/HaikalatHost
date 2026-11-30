package com.haikalat.check.compat;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.item.*;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.*;
import rearth.oritech.block.blocks.accelerator.AcceleratorRingBlock;
import rearth.oritech.block.entity.accelerator.*;
import rearth.oritech.block.entity.arcane.*;
import rearth.oritech.block.entity.reactor.*;
import rearth.oritech.util.Geometry;
import java.util.*;
import java.util.concurrent.*;

/** Real running machines, energy consumption, soul collection and vanilla Wither construction. */
final class OritechScenario {
    private static String mode = "";
    private static BlockPos controller;
    private static final List<BlockPos> motors = new ArrayList<>(), catalysts = new ArrayList<>();
    private static final Set<String> visitedGates = new ConcurrentSkipListSet<>(), screens = new ConcurrentSkipListSet<>();
    private static volatile double[] camera;
    private static volatile long peakEnergy, maxSpeed, motorEnergyUsed;
    private static volatile int activeTicks, particleTicks, trailTicks, guiTicks, peakSouls, progressPeak;
    private static volatile boolean enchanted, witherSpawned, witherArmored;
    private static volatile int witherCombatTicks;
    private static long initialMotorEnergy;
    private static WitherBoss wither;

    static void reset(ServerPlayer p) {
        mode="";controller=null;motors.clear();catalysts.clear();visitedGates.clear();screens.clear();camera=null;
        peakEnergy=0;maxSpeed=0;motorEnergyUsed=0;initialMotorEnergy=0;
        activeTicks=0;particleTicks=0;trailTicks=0;guiTicks=0;peakSouls=0;progressPeak=0;
        enchanted=false;witherSpawned=false;witherArmored=false;witherCombatTicks=0;wither=null;
    }

    private static BlockState state(String id) {
        var key=ResourceLocation.parse("oritech:"+id);
        CompatProbe.require(BuiltInRegistries.BLOCK.containsKey(key),"Missing block "+key);
        return BuiltInRegistries.BLOCK.get(key).defaultBlockState();
    }

    private static ItemStack item(String id,int count) {
        var key=ResourceLocation.parse(id);
        CompatProbe.require(BuiltInRegistries.ITEM.containsKey(key),"Missing item "+key);
        return new ItemStack(BuiltInRegistries.ITEM.get(key),count);
    }

    private static void place(ServerPlayer p,BlockPos pos,BlockState state) {
        p.serverLevel().setBlockAndUpdate(pos,state);
    }

    private static void arena(ServerPlayer p) throws Exception {
        CompatProbe.command(p,"fill -36 200 -24 40 230 44 minecraft:air");
        CompatProbe.command(p,"fill -36 199 -24 40 199 44 minecraft:smooth_stone");
        CompatProbe.command(p,"weather clear");
        CompatProbe.command(p,"time set day");
        camera=new double[]{0.5,202,-9.5,0,12};
    }

    static void build(ServerPlayer p,JsonObject action) throws Exception {
        mode=action.get("machine").getAsString();arena(p);
        switch(mode) {
            case "reactor" -> reactor(p);
            case "accelerator" -> accelerator(p);
            case "arcane" -> arcane(p);
            default -> throw new IllegalArgumentException(mode);
        }
        CompatProbe.record("Built Oritech "+mode+" controller="+controller);
    }

    private static void reactor(ServerPlayer p) throws Exception {
        controller=new BlockPos(0,201,1);
        CompatProbe.command(p,"fill -3 199 1 3 203 7 oritech:reactor_wall");
        CompatProbe.command(p,"fill -2 200 2 2 202 6 oritech:reactor_vent");
        // Expose the interior components and retain the required edge frame.
        CompatProbe.command(p,"fill -2 203 2 2 203 6 minecraft:air");
        for(int x:new int[]{-1,1}) for(int z:new int[]{3,5}) {
            for(int y=200;y<=202;y++) place(p,new BlockPos(x,y,z),state("reactor_rod"));
            var port=new BlockPos(x,203,z);
            place(p,port,state("reactor_fuel_port"));
            var fuel=(ReactorFuelPortEntity)p.level().getBlockEntity(port);
            fuel.inventory.setItem(0,item("oritech:uranium_pellet",32));
        }
        place(p,controller,state("reactor_controller").setValue(BlockStateProperties.HORIZONTAL_FACING,Direction.NORTH));
        place(p,new BlockPos(3,201,4),state("reactor_energy_port").setValue(BlockStateProperties.FACING,Direction.EAST));
        var reactor=(ReactorControllerBlockEntity)p.level().getBlockEntity(controller);
        reactor.init(p);
        CompatProbe.require(reactor.active,"Reactor multiblock invalid");
        CompatProbe.record("Validated reactor bounds "+reactor.areaMin+" "+reactor.areaMax);
    }

    private static BlockState bend(Vec3i incoming,Vec3i outgoing) {
        boolean straight=incoming.getX()==0 || incoming.getZ()==0;
        for(var facing:Direction.Plane.HORIZONTAL) for(int bent=1;bent<=2;bent++) {
            var back=Geometry.getBackward(facing);
            var front=Geometry.getForward(facing).offset(bent==1?Geometry.getLeft(facing):Geometry.getRight(facing));
            boolean matches=straight ? back.equals(incoming.multiply(-1)) && front.equals(outgoing)
                    : back.equals(outgoing) && front.equals(incoming.multiply(-1));
            if(matches) return state("accelerator_ring").setValue(BlockStateProperties.HORIZONTAL_FACING,facing)
                    .setValue(AcceleratorRingBlock.BENT,bent);
        }
        throw new IllegalArgumentException("No accelerator bend "+incoming+" -> "+outgoing);
    }

    private static void accelerator(ServerPlayer p) {
        controller=new BlockPos(-8,201,0);
        var facing=Direction.NORTH;
        place(p,controller,state("accelerator_controller").setValue(BlockStateProperties.HORIZONTAL_FACING,facing));
        var start=new BlockPos(Geometry.offsetToWorldPosition(facing,new Vec3i(1,0,0),controller));
        var d=Geometry.getRight(facing);var q=Geometry.getForward(facing);
        var dirs=List.of(d,d.offset(q),q,d.multiply(-1).offset(q),d.multiply(-1),d.multiply(-1).offset(q.multiply(-1)),q.multiply(-1),d.offset(q.multiply(-1)));
        var cursor=start;
        for(int side=0;side<8;side++) {
            var dir=dirs.get(side);int length=side%2==0?6:4;
            place(p,cursor,bend(dirs.get((side+7)%8),dir));
            for(int k=2;k<length;k+=2) {
                var pos=cursor.offset(dir.multiply(k));
                place(p,pos,state("accelerator_motor"));
                var motor=(AcceleratorMotorBlockEntity)p.level().getBlockEntity(pos);
                var energy=motor.getEnergyStorage(null);energy.setAmount(energy.getCapacity());
                initialMotorEnergy+=energy.getAmount();motors.add(pos);
            }
            cursor=cursor.offset(dir.multiply(length));
        }
        CompatProbe.require(cursor.equals(start),"Accelerator loop did not close");
        var accelerator=(AcceleratorControllerBlockEntity)p.level().getBlockEntity(controller);
        accelerator.inventory.setItem(0,new ItemStack(Items.IRON_INGOT,16));
        camera=new double[]{-11.5,214,-26.5,0,31};
        CompatProbe.record("Real octagonal accelerator start="+start+" powered motors="+motors.size());
    }

    private static void arcane(ServerPlayer p) throws Exception {
        controller=new BlockPos(0,200,6);
        place(p,controller,state("enchanter_block"));
        var enchanter=(EnchanterBlockEntity)p.level().getBlockEntity(controller);
        enchanter.getEnergyStorage(null).setAmount(enchanter.getEnergyStorage(null).getCapacity());
        for(int x:new int[]{-6,-2,2,6}) for(int z:new int[]{2,10}) {
            var pos=new BlockPos(x,200,z);place(p,pos,state("enchantment_catalyst_block"));catalysts.add(pos);
            var catalyst=(EnchantmentCatalystBlockEntity)p.level().getBlockEntity(pos);
            catalyst.energyStorage.setAmount(catalyst.energyStorage.getCapacity());
        }
        CompatProbe.command(p,"gamerule doMobLoot false");
        CompatProbe.command(p,"setblock 10 199 5 minecraft:soul_soil");
        place(p,new BlockPos(10,200,5),state("wither_crop_block"));
        camera=new double[]{0.5,202,-10.5,0,12};
    }

    static void startEnchanting(ServerPlayer p) {
        var enchanter=(EnchanterBlockEntity)p.level().getBlockEntity(controller);
        enchanter.selectedEnchantment=ResourceLocation.parse("minecraft:unbreaking");
        enchanter.inventory.setItem(0,new ItemStack(Items.DIAMOND_PICKAXE));
        CompatProbe.record("Selected Unbreaking through installed machine fields, souls produced by actual death events");
    }

    static void witherRitual(ServerPlayer p) throws Exception {
        p.closeContainer();p.setGameMode(GameType.SURVIVAL);
        CompatProbe.command(p,"effect give @s minecraft:resistance 1000000 4 true");
        CompatProbe.command(p,"effect give @s minecraft:regeneration 1000000 2 true");
        CompatProbe.command(p,"fill 14 202 8 16 202 8 minecraft:soul_sand");
        CompatProbe.command(p,"setblock 15 201 8 minecraft:soul_sand");
        CompatProbe.command(p,"setblock 14 203 8 minecraft:wither_skeleton_skull");
        CompatProbe.command(p,"setblock 15 203 8 minecraft:wither_skeleton_skull");
        p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.WITHER_SKELETON_SKULL));
        var pos=new BlockPos(16,202,8);
        var result=p.gameMode.useItemOn(p,p.level(),p.getMainHandItem(),InteractionHand.MAIN_HAND,
                new BlockHitResult(pos.getCenter().add(0,0.5,0),Direction.UP,pos,false));
        p.containerMenu.broadcastChanges();
        CompatProbe.record("Completed vanilla Wither soul-sand/skull structure through item use "+result);
    }

    static void gui(ServerPlayer p) {
        p.closeContainer();
        camera=new double[]{controller.getX()+0.5,controller.getY(),controller.getZ()-3.5,0,5};
        p.connection.teleport(camera[0],camera[1],camera[2],0,5);
        var result=p.gameMode.useItemOn(p,p.level(),ItemStack.EMPTY,InteractionHand.MAIN_HAND,
                new BlockHitResult(controller.getCenter(),Direction.NORTH,controller,false));
        CompatProbe.record("Oritech normal machine interaction "+result+" menu="+p.containerMenu.getClass().getName());
    }

    static void close(ServerPlayer p) {p.closeContainer();}

    static void tick(ServerPlayer p,int tick) {
        if(controller==null) return;
        var entity=p.level().getBlockEntity(controller);
        if(entity instanceof ReactorControllerBlockEntity reactor) {
            if(reactor.active) activeTicks++;
            peakEnergy=Math.max(peakEnergy,reactor.energyStorage.getAmount());
        }
        if(entity instanceof AcceleratorControllerBlockEntity accelerator) {
            var particle=accelerator.getParticle();
            if(particle!=null) {particleTicks++;maxSpeed=Math.max(maxSpeed,particle.velocity);visitedGates.add(particle.lastGate.toShortString());}
            long remaining=0;
            for(var pos:motors) remaining+=((AcceleratorMotorBlockEntity)p.level().getBlockEntity(pos)).getEnergyStorage(null).getAmount();
            motorEnergyUsed=Math.max(motorEnergyUsed,initialMotorEnergy-remaining);
        }
        if(entity instanceof EnchanterBlockEntity enchanter) {
            int souls=0;
            for(var pos:catalysts) souls+=((EnchantmentCatalystBlockEntity)p.level().getBlockEntity(pos)).collectedSouls;
            peakSouls=Math.max(peakSouls,souls);progressPeak=Math.max(progressPeak,enchanter.progress);
            enchanted|=!enchanter.inventory.getItem(1).isEmpty() && enchanter.inventory.getItem(1).isEnchanted();
            if(tick>=40 && tick<=340 && tick%20==0) for(var pos:catalysts) {
                var cow=EntityType.COW.create(p.level());
                cow.moveTo(pos.getX()+0.5,pos.getY()+1.5,pos.getZ()+0.5,0,0);
                p.serverLevel().addFreshEntity(cow);cow.hurt(p.damageSources().playerAttack(p),10000);
            }
            for(var mob:p.serverLevel().getAllEntities()) if(mob instanceof WitherBoss boss && boss.isAlive()) {
                if (wither != boss) {
                    wither = boss;
                    CompatProbe.record("Following the summoned Wither from the fixture camera; boss AI remains active");
                }
                witherSpawned = true;
                aimAtWither(p, boss);
                if(boss.getTarget()!=null && boss.getInvulnerableTicks()==0) witherCombatTicks++;
                witherArmored|=boss.isPowered();
                if(tick==1100 && boss.getInvulnerableTicks()==0) boss.hurt(p.damageSources().playerAttack(p),boss.getMaxHealth()*0.65f);
            }
            p.setHealth(p.getMaxHealth());
        }
    }

    private static void aimAtWither(ServerPlayer player, WitherBoss boss) {
        // Keep the player's anchor fixed. The old machine-facing view could miss the ritual at
        // x=15 and depended on the boss flying into frame, especially with other mobs present.
        double[] view = camera;
        if (view == null) return;
        Vec3 center = boss.getBoundingBox().getCenter();
        double x = center.x - view[0], y = center.y - view[1] - player.getEyeHeight(), z = center.z - view[2];
        view[3] = Math.toDegrees(Math.atan2(-x, z));
        view[4] = -Math.toDegrees(Math.atan2(y, Math.hypot(x, z)));
    }

    static void tickClient(Minecraft mc) {
        if(controller==null) return;
        if(mc.screen!=null && mc.screen.getClass().getName().startsWith("rearth.oritech")) {
            guiTicks++;screens.add(mc.screen.getClass().getName());
        }
        if(mc.level.getBlockEntity(controller) instanceof AcceleratorControllerBlockEntity accelerator
                && accelerator.displayTrail!=null && accelerator.displayTrail.size()>1) trailTicks++;
    }

    static double[] anchor() {return camera;}

    static Map<String,Object> evidence() {
        var data=new LinkedHashMap<String,Object>();
        data.put("machine",mode);data.put("activeTicks",activeTicks);data.put("peakReactorEnergy",peakEnergy);
        data.put("particleTicks",particleTicks);data.put("maxParticleSpeed",maxSpeed);data.put("visitedGates",new ArrayList<>(visitedGates));
        data.put("motorEnergyUsed",motorEnergyUsed);data.put("clientTrailTicks",trailTicks);
        data.put("guiTicks",guiTicks);data.put("screens",new ArrayList<>(screens));data.put("peakCollectedSouls",peakSouls);
        data.put("enchantProgressPeak",progressPeak);data.put("enchantedOutput",enchanted);
        data.put("vanillaWitherSpawned",witherSpawned);data.put("witherCombatTicks",witherCombatTicks);data.put("witherArmored",witherArmored);
        return data;
    }

    static void verify() {
        CompatProbe.require(guiTicks>30,"Machine GUI did not render "+mode);
        switch(mode) {
            case "reactor" -> CompatProbe.require(activeTicks>100 && peakEnergy>0,"Reactor did not generate energy");
            case "accelerator" -> CompatProbe.require(particleTicks>200 && maxSpeed>3 && visitedGates.size()>8
                    && motorEnergyUsed>0 && trailTicks>100,"Accelerator did not circulate and accelerate particles "+evidence());
            case "arcane" -> CompatProbe.require(peakSouls>30 && progressPeak>0 && enchanted && witherSpawned
                    && witherCombatTicks>100 && witherArmored,"Arcane machine or Wither encounter incomplete "+evidence());
        }
    }
}

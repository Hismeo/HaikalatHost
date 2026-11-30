package com.haikalat.check.compat;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.phys.*;
import java.util.*;
import java.util.concurrent.*;

final class BossScenario {
    private static final Set<String> expected = new ConcurrentSkipListSet<>();
    private static final Set<String> observedEntities = new ConcurrentSkipListSet<>();
    private static final Set<String> phases = new ConcurrentSkipListSet<>();
    private static final Map<String,Integer> targetedTicks = new ConcurrentHashMap<>();
    private static final Map<String,Integer> liveTicks = new ConcurrentHashMap<>();
    private static final Map<String,Float> initialHealth = new ConcurrentHashMap<>(), minimumHealth = new ConcurrentHashMap<>();
    private static final List<String> structures = new ArrayList<>();
    private static volatile double[] camera;
    private static BlockPos device;
    private static int deviceActiveTicks, removedEnergyBlocks;
    private static boolean compassProduced, phaseDamageRequested;
    private static String mode="";

    static void reset(ServerPlayer p) {
        expected.clear(); observedEntities.clear(); phases.clear(); targetedTicks.clear();liveTicks.clear();
        initialHealth.clear();minimumHealth.clear();structures.clear();camera=null;device=null;
        deviceActiveTicks=0;removedEnergyBlocks=0;compassProduced=false;phaseDamageRequested=false;mode="";
        if(p.serverLevel()!=p.server.overworld()) p.teleportTo(p.server.overworld(),0.5,200,-10.5,0,8);
    }

    private static void arena(ServerPlayer p,ServerLevel level) throws Exception {
        if(p.serverLevel()!=level) p.teleportTo(level,0.5,200,-10.5,0,8);
        for(int x=-3;x<=3;x++) for(int z=-3;z<=3;z++) level.getChunk(x,z);
        CompatProbe.command(p,"fill -40 190 -40 40 235 48 minecraft:air");
        CompatProbe.command(p,"fill -40 199 -40 40 199 48 minecraft:smooth_stone");
        CompatProbe.command(p,"weather clear");
        p.setGameMode(GameType.SURVIVAL);
        CompatProbe.command(p,"effect give @s minecraft:resistance 1000000 4 true");
        CompatProbe.command(p,"effect give @s minecraft:regeneration 1000000 2 true");
        CompatProbe.command(p,"effect give @s minecraft:fire_resistance 1000000 0 true");
        CompatProbe.command(p,"effect give @s minecraft:night_vision 1000000 0 true");
        camera=new double[]{0.5,200,-14.5,0,5};
    }

    private static void template(ServerPlayer p,String id,BlockPos origin) {
        var template=p.server.getStructureManager().get(ResourceLocation.parse(id)).orElseThrow();
        var settings=new StructurePlaceSettings().setIgnoreEntities(true);
        CompatProbe.require(template.placeInWorld(p.serverLevel(),origin,origin,settings,p.getRandom(),2),"Template failed " + id);
        structures.add(id + " origin="+origin+" size="+template.getSize());
        CompatProbe.record("Placed real template " + structures.getLast());
    }

    static void eternal(ServerPlayer p,JsonObject action) throws Exception {
        mode="eternal";
        String boss=action.get("boss").getAsString(); expected.add("eternal_starlight:"+boss);
        var dimension=p.server.getLevel(ResourceKey.create(Registries.DIMENSION,ResourceLocation.parse("eternal_starlight:starlight")));
        CompatProbe.require(dimension!=null,"Starlight dimension missing");
        arena(p,dimension);
        CompatProbe.command(p,"time set midnight");
        if(action.has("template")) {
            String id=action.get("template").getAsString();
            var data=p.server.getStructureManager().get(ResourceLocation.parse(id)).orElseThrow();
            var spawner=BuiltInRegistries.BLOCK.get(ResourceLocation.parse("eternal_starlight:"+boss+"_spawner"));
            var blocks=data.filterBlocks(BlockPos.ZERO,new StructurePlaceSettings(),spawner);
            CompatProbe.require(!blocks.isEmpty(),"Boss spawner missing from template " + id);
            var origin=new BlockPos(0,200,8).subtract(blocks.getFirst().pos());
            template(p,id,origin);
            camera=new double[]{origin.getX()+12.5,origin.getY()+4,origin.getZ()+4.5,0,-5};
        } else {
            // The garden uses procedural placement. Build its installed maze pieces around the spawner.
            for(int x=-2;x<=2;x++) for(int z=0;z<=4;z++) {
                template(p,"eternal_starlight:cursed_garden/maze_all_connection",new BlockPos(x*3-1,200,z*3+1));
            }
            CompatProbe.command(p,"setblock 0 201 10 eternal_starlight:"+boss+"_spawner");
        }
        p.connection.teleport(camera[0],camera[1],camera[2],(float)camera[3],(float)camera[4]);
    }

    static void confluence(ServerPlayer p,JsonObject action) throws Exception {
        mode="confluence";arena(p,p.server.overworld());CompatProbe.command(p,"time set midnight");
        for(var name:action.getAsJsonArray("bosses")) expected.add(name.getAsString());
        if(action.has("device")) {
            device=new BlockPos(0,200,5);
            CompatProbe.command(p,"setblock 0 200 5 "+action.get("device").getAsString());
            var hit=new BlockHitResult(device.getCenter(),Direction.UP,device,false);
            var result=p.gameMode.useItemOn(p,p.level(),ItemStack.EMPTY,InteractionHand.MAIN_HAND,hit);
            CompatProbe.record("Activated boss device " + result);
        } else {
            for(String id:expected) {
                var type=BuiltInRegistries.ENTITY_TYPE.get(ResourceLocation.parse(id));
                var entity=type.create(p.level());CompatProbe.require(entity instanceof Mob,"Boss missing " + id);
                var mob=(Mob)entity;mob.moveTo(0,205,8,180,0);
                mob.finalizeSpawn(p.serverLevel(),p.serverLevel().getCurrentDifficultyAt(mob.blockPosition()),MobSpawnType.COMMAND,null);
                mob.getClass().getMethod("initializeSummonedCombat",net.minecraft.world.entity.player.Player.class).invoke(mob,p);
                mob.setTarget(p);mob.setPersistenceRequired();mob.addTag("compat_fixture");p.serverLevel().addFreshEntity(mob);
                CompatProbe.record("Initialized summoned boss encounter " + id);
            }
        }
    }

    static void altar(ServerPlayer p) throws Exception {
        mode="altar";arena(p,p.server.overworld());p.setGameMode(GameType.CREATIVE);
        CompatProbe.command(p,"time set day");
        template(p,"confluence:dungeon_altar/dungeon_altar",new BlockPos(-3,198,3));
        CompatProbe.command(p,"setblock -6 200 5 confluence:demon_altar");
        CompatProbe.command(p,"setblock 6 200 5 confluence:crimson_altar");
        CompatProbe.command(p,"item replace entity @s weapon.mainhand with confluence:meteor_compass");
        camera=new double[]{0.5,201,-7.5,0,9};
    }

    static void altarUse(ServerPlayer p) {
        var pos=new BlockPos(0,199,6);
        var hit=new BlockHitResult(pos.getCenter(),Direction.UP,pos,false);
        var result=p.gameMode.useItemOn(p,p.level(),p.getMainHandItem(),InteractionHand.MAIN_HAND,hit);
        CompatProbe.record("Dungeon altar normal item use " + result);
    }

    static void weaken(ServerPlayer p) throws Exception {
        phaseDamageRequested = true;
        for(var entity:p.serverLevel().getAllEntities()) if(entity instanceof Mob mob && expected.contains(id(mob))) {
            if(id(mob).equals("eternal_starlight:starlight_golem")) {
                var origin=mob.blockPosition();
                for(var pos:BlockPos.betweenClosed(origin.offset(-28,-15,-28),origin.offset(28,15,28))) {
                    if(BuiltInRegistries.BLOCK.getKey(p.level().getBlockState(pos).getBlock()).toString().equals("eternal_starlight:energy_block")) {
                        p.serverLevel().destroyBlock(pos,false);removedEnergyBlocks++;
                    }
                }
            }
            // Phase-boundary fixture applies ordinary player damage after disabling shield sources.
            boolean accepted=mob.hurt(p.damageSources().playerAttack(p),mob.getMaxHealth()*0.85f);
            CompatProbe.record("Boss phase damage " + id(mob)+" accepted="+accepted+" health="+mob.getHealth());
            if(id(mob).equals("eternal_starlight:lunar_monstrosity")) mob.igniteForSeconds(12);
        }
    }

    private static String id(Entity e) { return BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString(); }

    static void tick(ServerPlayer p,int tick) throws Exception {
        if(mode.isEmpty()) return;
        if(device!=null && p.level().getBlockState(device).getProperties().stream().anyMatch(prop->prop.getName().equals("active"))) {
            if(p.level().getBlockState(device).toString().contains("active=true")) deviceActiveTicks++;
        }
        for(var entity:p.serverLevel().getAllEntities()) {
            String type=id(entity);
            if(type.startsWith("eternal_starlight:") || type.startsWith("confluence:")) observedEntities.add(type);
            if(entity instanceof ItemEntity item && BuiltInRegistries.ITEM.getKey(item.getItem().getItem()).toString().equals("confluence:dungeon_compass")) compassProduced=true;
            if(!(entity instanceof Mob mob) || !expected.contains(type)) continue;
            mob.addTag("compat_fixture");liveTicks.merge(type,1,Integer::sum);
            initialHealth.putIfAbsent(type,mob.getHealth());minimumHealth.merge(type,mob.getHealth(),Math::min);
            if(mob.getTarget()!=null) targetedTicks.merge(type,1,Integer::sum);
            if (phaseDamageRequested && tick % 12 == 0 && type.equals("eternal_starlight:starlight_golem")
                    && mob.getHealth() > mob.getMaxHealth() * 0.18f
                    && Boolean.FALSE.equals(mob.getClass().getMethod("hasProtection").invoke(mob))) {
                boolean accepted = mob.hurt(p.damageSources().playerAttack(p), Math.max(1, mob.getHealth() - mob.getMaxHealth() * 0.05f));
                CompatProbe.record("Vulnerable golem damage accepted=" + accepted + " health=" + mob.getHealth());
            }
            if(tick%10==0) {
                var nbt=new CompoundTag();mob.saveWithoutId(nbt);
                for(String key:List.of("CombatState","Phase","phase","BehaviorState","behavior_state","SpecialStates")) if(nbt.contains(key)) phases.add(type+"/"+key+"="+nbt.get(key));
                for(String method:List.of("getPhase","getBehaviorState","hasProtection","getMode","getBeamTick","isShellOpen","isSecondPhase","getAttackState","getCombatState","isTransformed","isSpinning")) {
                    try { phases.add(type+"/"+method+"="+mob.getClass().getMethod(method).invoke(mob)); }
                    catch(NoSuchMethodException ignored) {}
                }
            }
        }
        for(var stack:p.getInventory().items) if(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals("confluence:dungeon_compass")) compassProduced=true;
        p.setHealth(p.getMaxHealth());
        if(mode.equals("confluence") && tick%10==0) {
            for(var entity:p.serverLevel().getAllEntities()) if(expected.contains(id(entity))) {
                // Keep moving airborne bosses in the actual camera frustum.
                camera=new double[]{entity.getX(),Math.max(200,entity.getY()-1),entity.getZ()-18,0,0};break;
            }
        }
    }

    static double[] anchor() { return camera; }

    static Map<String,Object> evidence() {
        var data=new LinkedHashMap<String,Object>();
        data.put("bossLiveTicks",new LinkedHashMap<>(liveTicks));data.put("targetedTicks",new LinkedHashMap<>(targetedTicks));
        data.put("observedEntityTypes",new ArrayList<>(observedEntities));data.put("observedStates",new ArrayList<>(phases));
        data.put("initialHealth",new LinkedHashMap<>(initialHealth));data.put("minimumHealth",new LinkedHashMap<>(minimumHealth));
        data.put("structures",new ArrayList<>(structures));data.put("deviceActiveTicks",deviceActiveTicks);
        data.put("removedEnergyBlocks",removedEnergyBlocks);data.put("dungeonCompassProduced",compassProduced);
        return data;
    }

    static void verify() {
        if(mode.equals("altar")) { CompatProbe.require(compassProduced,"Dungeon altar did not produce a dungeon compass");return; }
        for(String type:expected) {
            CompatProbe.require(liveTicks.getOrDefault(type,0)>100,"Boss did not spawn or persist " + type);
            CompatProbe.require(targetedTicks.getOrDefault(type,0)>50,"Boss did not enter combat " + type);
        }
        if(device!=null) CompatProbe.require(deviceActiveTicks>=300,"Boss device warmup did not run");
        CompatProbe.require(!phases.isEmpty(),"Boss state evidence missing");
        for(String type:expected) {
            if(type.equals("eternal_starlight:starlight_golem") || type.equals("eternal_starlight:lunar_monstrosity"))
                CompatProbe.require(phases.contains(type+"/getPhase=1"),"Late boss phase missing "+type);
            if(type.equals("confluence:retinazer") || type.equals("confluence:spazmatism"))
                CompatProbe.require(phases.contains(type+"/isTransformed=true"),"Twin transformation missing "+type);
            if(type.equals("confluence:skeletron_prime"))
                CompatProbe.require(phases.contains(type+"/isSpinning=true"),"Prime spin attack missing");
            if(type.equals("confluence:lunatic_cultist"))
                CompatProbe.require(observedEntities.contains("confluence:lunatic_cultist_clone"),"Cultist ritual clones missing");
        }
    }
}

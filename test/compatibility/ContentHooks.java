package com.haikalat.check.compat;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.ModList;
import java.util.*;

final class ContentHooks {
    private static int usingItemTicks;
    private static final Map<String,Integer> particlePeaks = new LinkedHashMap<>();
    private static String activeContent = "";

    static void reset(ServerPlayer player) {
        if (ModList.get().isLoaded("cobblemon")) CobblemonScenario.reset(player);
        if (ModList.get().isLoaded("tacz")) GunScenario.reset();
        BossScenario.reset(player);
        if (ModList.get().isLoaded("oritech")) OritechScenario.reset(player);
        usingItemTicks = 0;
        particlePeaks.clear();
        activeContent = "";
    }

    static void tick(ServerPlayer player,int tick,JsonObject scene) throws Exception {
        if (activeContent.equals("cobblemon")) CobblemonScenario.tick(player,tick);
        if (activeContent.equals("boss") || activeContent.equals("combined")) BossScenario.tick(player,tick);
        if (activeContent.equals("oritech") || activeContent.equals("combined")) OritechScenario.tick(player,tick);
    }

    static void tickClient(Minecraft mc,int tick,JsonObject scene) {
        if (mc.player.isUsingItem()) usingItemTicks++;
        if (activeContent.equals("oritech") || activeContent.equals("combined")) OritechScenario.tickClient(mc);
        if (scene.has("shoot")) GunScenario.tickClient(mc,tick,scene);
        if (ModList.get().isLoaded("particlerain")) {
            for (var entry : WeatherScenario.count(mc).entrySet()) particlePeaks.merge(entry.getKey(),entry.getValue(),Math::max);
        }
    }

    static double[] anchor() { return activeContent.equals("boss") ? BossScenario.anchor() : (activeContent.equals("oritech") || activeContent.equals("combined")) ? OritechScenario.anchor() : null; }

    static Map<String,Object> serverEvidence(ServerPlayer player) {
        if (activeContent.equals("combined")) return Map.of("boss",BossScenario.evidence(),"oritech",OritechScenario.evidence(),"gun",GunScenario.evidence(player));
        if (activeContent.equals("cobblemon")) return CobblemonScenario.evidence(player);
        if (activeContent.equals("gun")) return GunScenario.evidence(player);
        if (activeContent.equals("oritech")) return OritechScenario.evidence();
        if (activeContent.equals("boss")) return BossScenario.evidence();
        return Map.of();
    }

    static void client(Minecraft mc,String name,JsonObject action) {
        if (name.startsWith("gun_")) { GunScenario.client(mc,name); return; }
        throw new IllegalArgumentException(name);
    }

    static void verify(String name) {
        switch (name) {
            case "combined" -> {
                GunScenario.verify(); BossScenario.verify(); OritechScenario.verify(); CobblemonScenario.verifyModels();
                CompatProbe.require(particlePeaks.keySet().stream().anyMatch(id->id.contains("rain")),"Combined rain missing");
            }
            case "gun" -> GunScenario.verify();
            case "oritech" -> OritechScenario.verify();
            case "boss" -> BossScenario.verify();
            case "cobblemon_battle" -> CobblemonScenario.verifyBattle();
            case "cobblemon_models" -> CobblemonScenario.verifyModels();
            case "animation_use" -> CompatProbe.require(usingItemTicks>40,"Item use animation did not run " + usingItemTicks);
            case "weather_rain" -> CompatProbe.require(particlePeaks.keySet().stream().anyMatch(s->s.contains("rain")),"Rain particles missing " + particlePeaks);
            case "weather_snow" -> CompatProbe.require(particlePeaks.keySet().stream().anyMatch(s->s.contains("snow")),"Snow particles missing " + particlePeaks);
            case "weather_sand" -> CompatProbe.require(particlePeaks.keySet().stream().anyMatch(s->s.contains("dust")),"Sand particles missing " + particlePeaks);
            default -> throw new IllegalArgumentException(name);
        }
    }

    static void run(ServerPlayer player,String name,JsonObject action) throws Exception {
        switch (name) {
            case "combined_enable" -> activeContent="combined";
            case "eternal_boss" -> { activeContent="boss"; BossScenario.eternal(player,action); }
            case "confluence_boss" -> { activeContent="boss"; BossScenario.confluence(player,action); }
            case "confluence_altar" -> { activeContent="boss"; BossScenario.altar(player); }
            case "altar_use" -> BossScenario.altarUse(player);
            case "boss_weaken" -> BossScenario.weaken(player);
            case "oritech_build" -> { activeContent="oritech"; OritechScenario.build(player,action); }
            case "oritech_gui" -> OritechScenario.gui(player);
            case "oritech_close" -> OritechScenario.close(player);
            case "oritech_enchant" -> OritechScenario.startEnchanting(player);
            case "oritech_wither" -> OritechScenario.witherRitual(player);
            case "gun_equip" -> { activeContent="gun"; GunScenario.equip(player,action); }
            case "pokemon_models" -> { activeContent="cobblemon"; CobblemonScenario.models(player); }
            case "pokemon_battle" -> { activeContent="cobblemon"; CobblemonScenario.battle(player); }
            default -> throw new IllegalArgumentException("Unknown content hook " + name);
        }
    }

    static Map<String,Object> clientEvidence(Minecraft mc) throws ReflectiveOperationException {
        var data = new LinkedHashMap<String,Object>();
        var mods = ModList.get();
        data.put("usingItemClientTicks",usingItemTicks);
        data.put("particleTypePeaks",new LinkedHashMap<>(particlePeaks));
        data.put("biome",mc.level.getBiome(mc.player.blockPosition()).unwrapKey().orElseThrow().location().toString());
        if (activeContent.equals("combined")) {
            data.put("boss",BossScenario.evidence());data.put("oritech",OritechScenario.evidence());data.put("gun",GunScenario.clientEvidence());
        }
        if (activeContent.equals("gun")) data.putAll(GunScenario.clientEvidence());
        if (activeContent.equals("oritech")) data.putAll(OritechScenario.evidence());
        if (activeContent.equals("boss")) data.putAll(BossScenario.evidence());
        if (activeContent.equals("cobblemon")) data.putAll(CobblemonScenario.evidence(null));
        if (mods.isLoaded("skinlayers3d")) {
            var type=Class.forName("dev.tr7zw.skinlayers.api.PlayerData");
            for (String part : List.of("Head","Torso","LeftArm","RightArm","LeftLeg","RightLeg"))
                data.put("skinMesh"+part,type.getMethod("get"+part+"Mesh").invoke(mc.player)!=null);
        }
        if (mods.isLoaded("notenoughanimations")) {
            var type=Class.forName("dev.tr7zw.notenoughanimations.access.PlayerData");
            data.put("animationItemSwapTimer",type.getMethod("getItemSwapAnimationTimer").invoke(mc.player));
            data.put("animationLastSwapTick",type.getMethod("getLastAnimationSwapTick").invoke(mc.player));
        }
        if (mods.isLoaded("entityculling")) {
            var type=Class.forName("dev.tr7zw.entityculling.access.Cullable");
            int culled=0;
            for(var e:mc.level.entitiesForRendering()) if(type.isInstance(e) && Boolean.TRUE.equals(type.getMethod("isCulled").invoke(e))) culled++;
            data.put("culledEntities",culled);
        }
        return data;
    }
}

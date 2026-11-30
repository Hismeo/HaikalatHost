package com.haikalat.check.compat;

import com.google.gson.JsonObject;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.builder.GunItemBuilder;
import com.tacz.guns.api.item.builder.AmmoItemBuilder;
import com.tacz.guns.api.item.attachment.AttachmentType;
import com.tacz.guns.api.item.gun.FireMode;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import java.util.*;

final class GunScenario {
    private static final Map<String,Integer> shootResults = new LinkedHashMap<>();
    private static int lastShootTick, aimedTicks, fullAimTicks, lowestAmmo;
    private static volatile int reloadTicks, reloadedAmmo;
    private static boolean aimingRequested;

    static void reset() { shootResults.clear(); lastShootTick = -100; aimedTicks = 0; reloadTicks = 0; fullAimTicks = 0; lowestAmmo = Integer.MAX_VALUE; reloadedAmmo = 0; aimingRequested = false;
        com.tacz.guns.client.input.AimKey.AIM_KEY.setDown(false); }

    static void releaseInput(Minecraft mc) {
        aimingRequested = false;
        com.tacz.guns.client.input.AimKey.AIM_KEY.setDown(false);
        if (mc.player != null) IClientPlayerGunOperator.fromLocalPlayer(mc.player).aim(false);
    }

    static void equip(ServerPlayer player, JsonObject action) {
        String id=action.has("gun")?action.get("gun").getAsString():"tacz:ak47";
        var builder=GunItemBuilder.create().setId(ResourceLocation.parse(id)).setAmmoCount(30).setAmmoInBarrel(true).setFireMode(FireMode.AUTO);
        if(action.has("scope")) builder.putAttachment(AttachmentType.SCOPE,ResourceLocation.parse(action.get("scope").getAsString()));
        var gun=builder.build(player.registryAccess());
        CompatProbe.require(!gun.isEmpty(),"Gun missing " + id);
        player.setItemInHand(InteractionHand.MAIN_HAND,gun);
        var ammo = TimelessAPI.getCommonGunIndex(ResourceLocation.parse(id)).orElseThrow().getGunData().getAmmoId();
        player.getInventory().add(AmmoItemBuilder.create().setId(ammo).setCount(64).build());
        player.containerMenu.broadcastChanges();
        IGunOperator.fromLivingEntity(player).draw(player::getMainHandItem);
        CompatProbe.record("Equipped gun " + id + " " + gun.getComponents());
    }

    static void client(Minecraft mc,String name) {
        var operator=IClientPlayerGunOperator.fromLocalPlayer(mc.player);
        switch(name) {
            case "gun_draw" -> operator.draw(mc.player.getMainHandItem());
            case "gun_aim" -> { aimingRequested = true; operator.aim(true); }
            case "gun_unaim" -> { aimingRequested = false; operator.aim(false); }
            case "gun_reload" -> operator.reload();
            case "gun_inspect" -> operator.inspect();
            default -> throw new IllegalArgumentException(name);
        }
        CompatProbe.record("Client gun action " + name);
    }

    static void tickClient(Minecraft mc,int tick,JsonObject scene) {
        // Keep the scripted ADS sequence active when the visible test window loses focus.
        if(mc.screen==null) {
            mc.setWindowActive(true);
            if (!mc.mouseHandler.isMouseGrabbed()) mc.mouseHandler.grabMouse();
        }
        com.tacz.guns.client.input.AimKey.AIM_KEY.setDown(aimingRequested && mc.screen==null);
        var op=IClientPlayerGunOperator.fromLocalPlayer(mc.player);
        if(op.isAim()) aimedTicks++;
        if(op.getClientAimingProgress(1) > 0.95f) fullAimTicks++;
        if(scene.has("shoot") && tick >= 80 && tick < 200 && tick-lastShootTick >= 3) {
            lastShootTick=tick;
            var result=op.shoot();
            shootResults.merge(result.name(),1,Integer::sum);
        }
    }

    static Map<String,Object> evidence(ServerPlayer p) {
        var operator=IGunOperator.fromLivingEntity(p);
        var state=operator.getSynReloadState();
        if(state.getCountDown()>0) reloadTicks++;
        var stack = p.getMainHandItem();
        var gun = IGun.getIGunOrNull(stack);
        int ammo = gun == null ? -1 : gun.getCurrentAmmoCount(stack);
        if (ammo >= 0) {
            lowestAmmo = Math.min(lowestAmmo, ammo);
            if (reloadTicks > 0) reloadedAmmo = Math.max(reloadedAmmo, ammo - lowestAmmo);
        }
        return Map.of("reloadState",state.getStateType().name(),"reloadCountdown",state.getCountDown(),
                "isAiming",operator.getSynIsAiming(),"reloadSamples",reloadTicks,"magazineAmmo",ammo,"reloadedAmmo",reloadedAmmo);
    }

    static Map<String,Object> clientEvidence() {
        return Map.of("shootResults",new LinkedHashMap<>(shootResults),"aimedClientTicks",aimedTicks,"reloadSamples",reloadTicks,"fullAimTicks",fullAimTicks,"reloadedAmmo",reloadedAmmo);
    }

    static void verify() {
        CompatProbe.require(shootResults.getOrDefault("SUCCESS",0)>3,"Gun did not fire " + shootResults);
        CompatProbe.require(aimedTicks>20 && fullAimTicks>20,"Gun ADS did not engage");
        CompatProbe.require(reloadTicks>0 && reloadedAmmo>0,"Gun reload did not refill the magazine");
    }
}

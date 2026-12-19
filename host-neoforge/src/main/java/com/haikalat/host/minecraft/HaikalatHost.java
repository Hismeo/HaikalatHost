package com.haikalat.host.minecraft;

import com.haikalat.host.bootstrap.HostOptions;
import com.haikalat.host.minecraft.lifecycle.WorldSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;

@Mod(value = HaikalatHost.MOD_ID, dist = Dist.CLIENT)
public final class HaikalatHost {
    public static final String MOD_ID = "haikalathost";

    public HaikalatHost() {
        if (HostOptions.ENABLED) NeoForge.EVENT_BUS.addListener(HaikalatHost::unload);
    }

    private static void unload(ChunkEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel level
                && Minecraft.getInstance().levelRenderer instanceof WorldSource source) {
            var pos = event.getChunk().getPos();
            source.host$world().unloaded(level, pos.x, pos.z);
        }
    }
}

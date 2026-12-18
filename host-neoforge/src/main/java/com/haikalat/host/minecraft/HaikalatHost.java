package com.haikalat.host.minecraft;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import com.haikalat.host.minecraft.neoforge.stage.ChunkEvents;
import com.haikalat.host.bootstrap.HostOptions;

@Mod(value = HaikalatHost.MOD_ID, dist = Dist.CLIENT)
public final class HaikalatHost {
    public static final String MOD_ID = "haikalathost";

    public HaikalatHost() {
        if (HostOptions.ENABLED) NeoForge.EVENT_BUS.addListener(ChunkEvents::unload);
    }
}

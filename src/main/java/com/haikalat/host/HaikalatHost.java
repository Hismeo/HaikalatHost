package com.haikalat.host;

import com.haikalat.host.client.ClientTerrainConfig;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.fml.common.Mod;

@Mod(value = HaikalatHost.MOD_ID, dist = Dist.CLIENT)
public final class HaikalatHost {
    public static final String MOD_ID = "haikalathost";

    public HaikalatHost(ModContainer container, IEventBus modBus) {
        ClientTerrainConfig.register(container, modBus);
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
    }
}

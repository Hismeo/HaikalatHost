package fixture.host;

import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

public final class Empty {
    static long invoked;

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void stage(RenderLevelStageEvent event) {
        invoked++;
    }
}

package fixture.host;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL11C;

public final class Draw {
    static long invoked;

    @SubscribeEvent
    public static void stage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_WEATHER) return;
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL11C.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        invoked++;
    }
}

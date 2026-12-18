package com.haikalat.host.minecraft.frame;

import com.haikalat.host.renderer.api.HostRenderer;
import com.haikalat.host.renderer.api.frame.FrameData.Tick;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;

/** Same-thread client lifetime. A world reload replaces only the level-scoped engine. */
public final class FrameRuntime implements AutoCloseable {
    private final HostRenderer.Frames frames = new HostRenderer.Frames();
    private final boolean supported = HostRenderer.supported();
    private final FrameValues values;
    private final ClientCollector input;
    private final ClientDrawer output;
    private boolean announced;

    public FrameRuntime(Minecraft client) {
        values = new FrameValues(client);
        input = new ClientCollector(values);
        output = new ClientDrawer(values);
    }

    public boolean render(boolean renderLevel, long startNs, boolean query) {
        if (!canRender()) return false;
        if (!announced) {
            LogUtils.getLogger().info("HaikalatHost owns the client frame on {}", Thread.currentThread().getName());
            announced = true;
        }
        return frames.render(new Tick(renderLevel, startNs, query), input, output);
    }

    private boolean canRender() {
        var client = values.client;
        if (!supported || !client.isSameThread() || !RenderSystem.isOnRenderThread()) return false;
        if (client.getMainRenderTarget().getClass() != MainTarget.class) return false;
        var engine = values.world.engine();
        return engine == null ? client.level == null : !engine.active();
    }

    @Override public void close() { frames.close(); }
}

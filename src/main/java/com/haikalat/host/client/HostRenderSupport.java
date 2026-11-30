package com.haikalat.host.client;

import com.kaleblangley.haikalat.backend.GlCapabilityContract;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;

/** Selects a path once, on Minecraft's main GL context, before Host takes ownership of any GL name. */
public final class HostRenderSupport {
    private enum Mode { UNINITIALIZED, NATIVE, VANILLA }
    private static volatile Mode mode = Mode.UNINITIALIZED;

    private HostRenderSupport() {}

    public static boolean initializeMainTarget() {
        RenderSystem.assertOnRenderThreadOrInit();
        if (mode == Mode.UNINITIALIZED) {
            if (Boolean.getBoolean("haikalathost.disableNativeRendering")) {
                mode = Mode.VANILLA;
                LogUtils.getLogger().info("Haikalat Host: using vanilla rendering (disabled by startup override)");
            } else {
                var report = GlCapabilityContract.inspectCurrent();
                mode = report.meetsRequirements() ? Mode.NATIVE : Mode.VANILLA;
                if (mode == Mode.VANILLA) {
                    LogUtils.getLogger().warn("Haikalat Host: using vanilla rendering; the GPU/driver does not meet Core 0.28.2 requirements. {}",
                            report.summary());
                } else {
                    LogUtils.getLogger().info("Haikalat Host: native rendering enabled (Core 0.28.2)");
                }
            }
        }
        return isEnabled();
    }

    public static boolean isEnabled() { return mode == Mode.NATIVE; }
}

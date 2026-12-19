package com.haikalat.check.performance;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/** Do not change the method whose stock fingerprint the client under test checks. */
public final class ProbeMixins implements IMixinConfigPlugin {
    @Override public boolean shouldApplyMixin(String target, String mixin) {
        boolean full = Boolean.getBoolean("hostperf.expectFrame");
        boolean window = Boolean.getBoolean("hostperf.splitWindow");
        return switch (mixin.substring(mixin.lastIndexOf('.') + 1)) {
            case "WindowTimerMixin" -> window;
            case "SwapMixin", "FlipTimerMixin", "FrameReadbackMixin" -> !window;
            case "FrameTimerMixin", "FrameClockMixin" -> full;
            // An injected timer in the stock caller would itself force the handoff under test.
            case "LevelTimerMixin" -> !full && (!Boolean.getBoolean("hostperf.competingFrame")
                    || Boolean.getBoolean("hostperf.quietFrame"));
            case "VisualClockMixin" -> !full;
            default -> true;
        };
    }

    @Override public void onLoad(String pkg) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> own, Set<String> other) {}
    @Override public List<String> getMixins() { return List.of(); }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}

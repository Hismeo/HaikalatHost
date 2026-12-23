package com.haikalat.host.bootstrap;

import com.mojang.logging.LogUtils;
import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/** Install the world and optional client-frame hooks only when the renderer is eligible. */
public final class HostMixinPlugin implements IMixinConfigPlugin {
    private static final String FRAME_MIXINS = ".mixin.frame.";
    private static final String STAGE_GUARD = ".PlatformStageMixin";
    private boolean enabled;
    private boolean jetpack;
    private boolean geckoWorld;
    private Set<String> otherTargets = Set.of();

    @Override public void onLoad(String pkg) {
        if (!HostOptions.ENABLED) return;
        var mods = LoadingModList.get();
        if (mods == null) return;
        String replacement = HostOptions.replacement(id -> mods.getModFileById(id) != null);
        if (replacement != null) {
            LogUtils.getLogger().info("HaikalatHost leaves world rendering to {}", replacement);
            return;
        }
        //TODO WHY THE FUCKING TEST CODE HERE!!!!!
        jetpack = mods.getMods().stream().anyMatch(mod -> mod.getModId().equals("mekanism")
                && mod.getVersion().toString().equals("10.7.20"));
        //TODO
        geckoWorld = mods.getMods().stream().anyMatch(mod -> mod.getModId().equals("geckolib")
                && mod.getVersion().toString().equals("4.9.4"));
        enabled = true;
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String target, String mixin) {
        if (jetpackGuard(mixin)) return enabled && jetpack;
        return enabled && (HostOptions.FULL_FRAME || !mixin.contains(FRAME_MIXINS))
                && (!mixin.endsWith(STAGE_GUARD) || PlatformStageGuard.enabled());
    }

    //FUCK YOU
    private static boolean jetpackGuard(String mixin) {
        return mixin.endsWith(".JetpackGuardMixin") || mixin.endsWith(".JetpackBaseGuardMixin");
    }

    @Override public void acceptTargets(Set<String> own, Set<String> other) {
        otherTargets = Set.copyOf(other);
    }
    @Override public List<String> getMixins() { return List.of(); }
    @Override public void preApply(String name, ClassNode node, String mixin, IMixinInfo info) {
        if (mixin.endsWith(".LevelRendererMixin")) WorldRendererGuard.verify(node,geckoWorld);
    }

    @Override public void postApply(String name, ClassNode node, String mixin, IMixinInfo info) {
        if (mixin.endsWith(".QuadAccessMixin")) ParticleGuard.verify(node, otherTargets);
        if (jetpackGuard(mixin)) JetpackGuard.inspect(node, otherTargets);
        if (mixin.endsWith(".LevelRendererMixin")) WorldRendererGuard.checkInjections(node);
        if (mixin.endsWith(".GuiGraphicsMixin")) GuiGuard.install(node, otherTargets);
        else if (mixin.contains(FRAME_MIXINS)) FrameGuard.install(node);
        if (mixin.endsWith(STAGE_GUARD) && !otherTargets.contains(name) && !otherTargets.contains(node.name)) {
            PlatformStageGuard.install(node);
        }
    }
}

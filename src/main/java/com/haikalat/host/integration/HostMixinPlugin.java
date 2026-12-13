package com.haikalat.host.integration;

import com.mojang.logging.LogUtils;
import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/** Resolve ownership before applying hooks to Minecraft's rendering classes. */
public final class HostMixinPlugin implements IMixinConfigPlugin {
    private boolean terrain, post, itemQuads, modelParts, particleQuads, immediateSort, sceneColors, linkedSamplers;

    @Override
    public void onLoad(String mixinPackage) {
        if (!HostOptions.TERRAIN_REQUESTED && !HostOptions.POST_GRAPH && !HostOptions.ITEM_QUADS && !HostOptions.PARTICLE_QUADS
                && !HostOptions.MODEL_PARTS && !HostOptions.IMMEDIATE_SORT && !HostOptions.SCENE_COLORS
                && !HostOptions.LINKED_SAMPLERS) return;
        var loading = LoadingModList.get();
        if (loading == null) {
            LogUtils.getLogger().warn("Haikalat render hooks disabled: cannot determine renderer ownership");
            return;
        }
        String replacement = HostOptions.rendererReplacement(id -> loading.getModFileById(id) != null);
        if (replacement != null) {
            LogUtils.getLogger().info("Haikalat render hooks disabled because {} owns the renderer", replacement);
            return;
        }
        terrain = HostOptions.TERRAIN_REQUESTED;
        post = HostOptions.POST_GRAPH;
        itemQuads = HostOptions.ITEM_QUADS;
        modelParts = HostOptions.MODEL_PARTS;
        particleQuads = HostOptions.PARTICLE_QUADS;
        immediateSort = HostOptions.IMMEDIATE_SORT && loading.getModFileById("immediatelyfast") == null;
        sceneColors = HostOptions.SCENE_COLORS;
        linkedSamplers = HostOptions.LINKED_SAMPLERS;
    }

    @Override
    public boolean shouldApplyMixin(String targetClass, String mixinClass) {
        return switch (mixinClass.substring(mixinClass.lastIndexOf('.') + 1)) {
            case "LevelRendererMixin", "RenderSectionMixin", "VertexBufferMixin" -> terrain;
            case "SectionAdmissionMixin" -> terrain && HostOptions.SECTION_BUDGET > 0;
            case "BufferUploaderInvoker", "VertexBufferIndexInvoker", "PostChainMixin", "PostPassMixin" -> post;
            case "RenderTargetMixin" -> terrain || post;
            case "ItemRendererMixin", "ItemBufferMixin", "ItemNormalMixin" -> itemQuads;
            case "ModelPartMixin", "ModelPoseStackMixin", "ModelPoseAccessor", "ModelCubeMixin" -> modelParts;
            case "ParticleQuadMixin" -> particleQuads;
            case "ImmediateBatchMixin", "ImmediateMeshMixin" -> immediateSort;
            case "LevelSkyColorMixin", "FogColorMixin" -> sceneColors;
            case "ShaderInstanceMixin" -> linkedSamplers;
            default -> throw new IllegalArgumentException("Unclassified Haikalat mixin " + mixinClass);
        };
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public List<String> getMixins() { return List.of(); }
    @Override public void acceptTargets(Set<String> ownTargets, Set<String> otherTargets) {}
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}

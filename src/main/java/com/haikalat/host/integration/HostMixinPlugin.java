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
    private boolean particleBatch, cubeBatch;

    @Override
    public void onLoad(String mixinPackage) {
        if (!HostOptions.TERRAIN_REQUESTED && !HostOptions.POST_GRAPH && !HostOptions.ITEM_QUADS && !HostOptions.PARTICLE_QUADS
                && !HostOptions.MODEL_PARTS && !HostOptions.IMMEDIATE_SORT && !HostOptions.SCENE_COLORS
                && !HostOptions.LINKED_SAMPLERS) {
            LogUtils.getLogger().info("Haikalat render hooks idle. Add -Dhaikalathost.optimized=true to the JVM arguments to opt in.");
            return;
        }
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
        if (terrain && HostOptions.DIRECT_UPLOAD) {
            LogUtils.getLogger().info("Haikalat experimental direct upload enabled for stock {} section buffers",
                    HostOptions.VIRTUAL_OPAQUE ? "Solid, Cutout Mipped and Cutout" : "Solid");
        }
        post = HostOptions.POST_GRAPH;
        itemQuads = HostOptions.ITEM_QUADS;
        modelParts = HostOptions.MODEL_PARTS;
        particleQuads = HostOptions.PARTICLE_QUADS;
        boolean stockBatches = loading.getModFileById("immediatelyfast") == null;
        cubeBatch = stockBatches && HostOptions.CUBE_BATCH;
        particleBatch = stockBatches && HostOptions.PARTICLE_BATCH;
        immediateSort = stockBatches && HostOptions.IMMEDIATE_SORT;
        sceneColors = HostOptions.SCENE_COLORS;
        linkedSamplers = HostOptions.LINKED_SAMPLERS;
        LogUtils.getLogger().info("Haikalat render hooks configured: terrain={}, world={}, faces={}, sectionBudget={}, "
                        + "earlyFlush={}, linkedSamplers={}, sceneColors={}, postGraph={}, stockBatches={}, sectionVisibility={}",
                HostOptions.TERRAIN, terrain && HostOptions.WORLD_RENDERER, HostOptions.TERRAIN_FACES, HostOptions.SECTION_BUDGET,
                HostOptions.EARLY_TERRAIN_FLUSH, linkedSamplers, sceneColors, post, stockBatches,
                terrain && HostOptions.SECTION_VISIBILITY);
    }

    @Override
    public boolean shouldApplyMixin(String targetClass, String mixinClass) {
        return switch (mixinClass.substring(mixinClass.lastIndexOf('.') + 1)) {
            case "LevelRendererMixin", "RenderStageMixin", "RenderTargetMixin" -> terrain || post;
            case "LayerIteratorMixin" -> terrain && !HostOptions.WORLD_RENDERER;
            case "WorldRendererAccess" -> terrain && HostOptions.WORLD_RENDERER;
            case "RenderSectionMixin", "VertexBufferMixin" -> terrain;
            case "VirtualVertexBufferMixin" -> terrain && HostOptions.DIRECT_UPLOAD;
            case "SectionAdmissionMixin" -> terrain && HostOptions.SECTION_BUDGET > 0;
            case "VisGraphMixin" -> terrain && HostOptions.SECTION_VISIBILITY;
            case "BufferUploaderInvoker", "VertexBufferIndexInvoker", "PostChainMixin", "PostPassMixin" -> post;
            case "ItemRendererMixin", "ItemBufferMixin", "ItemNormalMixin" -> itemQuads;
            case "ModelPartMixin", "ModelPoseStackMixin", "ModelPoseAccessor", "ModelCubeMixin" -> modelParts;
            case "CubeBatchMixin", "CubeBufferMixin" -> cubeBatch;
            case "ParticleQuadMixin" -> particleQuads;
            case "ParticleBatchMixin", "ParticleBufferMixin" -> particleBatch;
            case "ImmediateBatchMixin", "ImmediateMeshMixin" -> immediateSort;
            case "LevelSkyColorMixin", "FogColorMixin" -> sceneColors;
            case "LinkedProgramMixin", "ProgramManagerMixin" -> terrain || post || linkedSamplers;
            case "ShaderInstanceMixin" -> linkedSamplers;
            default -> throw new IllegalArgumentException("Unclassified Haikalat mixin " + mixinClass);
        };
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public List<String> getMixins() { return List.of(); }
    @Override public void acceptTargets(Set<String> ownTargets, Set<String> otherTargets) {}
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {
        if (HostOptions.WORLD_RENDERER && mixin.endsWith(".LevelRendererMixin")) WorldRendererGuard.verify(node);
    }

    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {
        if (HostOptions.WORLD_RENDERER && mixin.endsWith(".LevelRendererMixin")) WorldRendererGuard.checkInjections(node);
    }
}

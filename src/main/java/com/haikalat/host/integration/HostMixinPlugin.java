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
    private boolean foreignShader, foreignSection, foreignTasks, foreignLighting, foreignChunks, foreignCompiler, foreignGraph;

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
            case "WorldRendererAccess", "ViewAreaMixin", "SectionDispatcherAccess", "RebuildTaskAccess" ->
                    terrain && HostOptions.WORLD_RENDERER;
            case "RenderSectionMixin", "VertexBufferMixin" -> terrain;
            case "VirtualVertexBufferMixin" -> terrain && HostOptions.DIRECT_UPLOAD;
            case "SectionAdmissionMixin" -> terrain && HostOptions.SECTION_BUDGET > 0;
            case "VisGraphMixin" -> terrain && HostOptions.SECTION_VISIBILITY;
            case "SectionCompilerMixin", "WeightedModelAccess", "SimpleModelAccess", "OcclusionGraphMixin", "VisibilityNodeMixin" ->
                    terrain && HostOptions.WORLD_RENDERER && HostOptions.SECTION_VISIBILITY;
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
    @Override public void acceptTargets(Set<String> ownTargets, Set<String> otherTargets) {
        // Some wrappers apply after postApply. A mod can also change uploaded values inside
        // Uniform without touching ShaderInstance.apply or the linked shader source.
        foreignShader = otherTargets.contains("net.minecraft.client.renderer.ShaderInstance")
                || otherTargets.contains("com.mojang.blaze3d.shaders.Uniform");
        foreignSection = otherTargets.contains("net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection");
        foreignChunks = otherTargets.contains("net.minecraft.client.multiplayer.ClientLevel")
                || otherTargets.contains("net.minecraft.client.multiplayer.ClientChunkCache");
        foreignLighting = foreignSection || foreignChunks || otherTargets.contains("net.minecraft.client.renderer.ViewArea");
        foreignGraph = foreignLighting || otherTargets.stream().anyMatch(name ->
                name.equals("net.minecraft.client.renderer.SectionOcclusionGraph")
                        || name.startsWith("net.minecraft.client.renderer.SectionOcclusionGraph$"));
        foreignTasks = foreignSection || otherTargets.contains("net.minecraft.client.renderer.chunk.SectionRenderDispatcher")
                || otherTargets.contains("net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$CompileTask")
                || otherTargets.contains("net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$RebuildTask");
        var compilerChanges = otherTargets.stream().filter(target -> switch (target) {
            case "net.minecraft.client.renderer.chunk.SectionCompiler", "net.minecraft.client.renderer.chunk.RenderChunkRegion",
                    "net.minecraft.client.renderer.chunk.VisGraph", "net.minecraft.client.renderer.chunk.RenderChunk",
                    "net.minecraft.client.renderer.block.BlockRenderDispatcher", "net.minecraft.client.renderer.block.ModelBlockRenderer",
                    "net.minecraft.client.renderer.block.BlockModelShaper", "net.minecraft.client.resources.model.SimpleBakedModel",
                    "net.minecraft.client.resources.model.WeightedBakedModel", "net.minecraft.world.level.block.Block",
                    "net.minecraft.world.level.block.RotatedPillarBlock", "net.minecraft.world.level.block.AirBlock",
                    "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase", "net.minecraft.world.level.block.state.BlockState",
                    "net.neoforged.neoforge.client.model.lighting.LightPipelineAwareModelBlockRenderer" -> true;
            default -> false;
        }).toList();
        foreignCompiler = foreignTasks || !compilerChanges.isEmpty();
        if (HostOptions.TERRAIN_STATS && foreignCompiler) {
            LogUtils.getLogger().info("Haikalat preserving section compiler: foreign tasks={}, targets={}", foreignTasks, compilerChanges);
        }
    }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {
        if (!HostOptions.WORLD_RENDERER) return;
        if (mixin.endsWith(".LevelRendererMixin")) {
            WorldRendererGuard.verify(node);
            if (!foreignGraph) WorldRendererGuard.checkVisibility(node);
        }
        if (!foreignLighting && mixin.endsWith(".ViewAreaMixin")) WorldRendererGuard.checkViewArea(node);
        if (!foreignLighting && mixin.endsWith(".RenderSectionMixin")) WorldRendererGuard.checkInvalidation(node);
        if (!foreignCompiler && mixin.endsWith(".SectionCompilerMixin")) WorldRendererGuard.checkCompiler(node);
        if (!foreignGraph && mixin.endsWith(".OcclusionGraphMixin")) WorldRendererGuard.checkGraph(node);
        if (!foreignGraph && mixin.endsWith(".VisibilityNodeMixin")) WorldRendererGuard.checkNode(node);
    }

    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {
        if (!HostOptions.WORLD_RENDERER) return;
        if (mixin.endsWith(".LevelRendererMixin")) WorldRendererGuard.checkInjections(node);
        if (!foreignSection && mixin.endsWith(".RenderSectionMixin")) WorldRendererGuard.checkSection(node, !foreignChunks);
        if (!foreignTasks && mixin.endsWith(".SectionDispatcherAccess")) WorldRendererGuard.checkDispatcher(node);
        if (!foreignTasks && mixin.endsWith(".RebuildTaskAccess")) WorldRendererGuard.checkRebuildTask(node);
        if (mixin.endsWith(".VertexBufferMixin")) WorldRendererGuard.checkBuffer(node);
        if (!foreignShader && mixin.endsWith(".LinkedProgramMixin") && target.endsWith(".ShaderInstance")) {
            WorldRendererGuard.checkShader(node);
        }
    }
}

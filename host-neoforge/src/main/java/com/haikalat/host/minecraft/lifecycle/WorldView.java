package com.haikalat.host.minecraft.lifecycle;

import com.haikalat.host.diagnostics.DrawCoverage;
import com.haikalat.host.minecraft.access.HostLevel;
import com.haikalat.host.minecraft.blaze3d.NativeTargets;
import com.haikalat.host.minecraft.blaze3d.ViewState;
import com.haikalat.host.minecraft.entity.BlockInput;
import com.haikalat.host.minecraft.entity.EntityInput;
import com.haikalat.host.minecraft.model.Items;
import com.haikalat.host.minecraft.model.Models;
import com.haikalat.host.minecraft.model.WorldFont;
import com.haikalat.host.minecraft.neoforge.stage.WorldHooks;
import com.haikalat.host.minecraft.overlay.Cracks;
import com.haikalat.host.minecraft.overlay.OverlayData;
import com.haikalat.host.minecraft.particle.ParticleInput;
import com.haikalat.host.minecraft.scene.Environment;
import com.haikalat.host.minecraft.section.SectionCapture;
import com.haikalat.host.renderer.api.input.*;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.InventoryMenu;
import org.joml.Matrix4f;

/** Client sampling and extension endpoints for one world and resource generation. */
final class WorldView implements WorldInput {
    private final Minecraft game;
    private final LevelRenderer renderer;
    private final ClientLevel level;
    private final NativeTargets targets;
    private final ViewState view;
    private final SectionCapture sections;
    private final EntityInput entities;
    private final BlockInput blocks;
    private final ParticleInput particles;
    private final OverlayData overlay;
    private final WorldHooks hooks;
    private final Environment environment;
    private FrameInput frame;
    private SkyState sky;

    WorldView(Minecraft game, LevelRenderer renderer, ClientLevel level, RenderBuffers buffers, DrawCoverage coverage) {
        this.game = game;
        this.renderer = renderer;
        this.level = level;
        targets = new NativeTargets(game, renderer);
        view = new ViewState(targets);
        environment = new Environment(game, level);
        hooks = new WorldHooks(level, renderer, buffers, targets, view);
        sections = new SectionCapture(game, level, hooks.airDispatch());
        var models = new Models();
        var items = new Items(game);
        var font = new WorldFont(game);
        var cracks = new Cracks(game, ((HostLevel) renderer).host$destruction());
        entities = new EntityInput(game, level, buffers, models, items, font, coverage);
        blocks = new BlockInput(game, level, buffers, models, items, font, cracks, coverage.blocks);
        particles = new ParticleInput(game, coverage.particles);
        overlay = new OverlayData(game, level, renderer, buffers, font, cracks);
    }

    void collect(DeltaTracker delta, boolean selection, Camera camera, GameRenderer gameRenderer,
                 LightTexture light, Matrix4f matrix, Matrix4f projection, int lightmap) {
        float tick = delta.getGameTimeDeltaPartialTick(false);
        game.getBlockEntityRenderDispatcher().prepare(level, camera, game.hitResult);
        game.getEntityRenderDispatcher().prepare(level, camera, game.crosshairPickEntity);
        level.pollLightUpdates();
        level.getChunkSource().getLightEngine().runLightUpdates();
        var eye = camera.getPosition();
        var frustum = renderer.getFrustum();
        if (frustum == null) {
            frustum = new Frustum(matrix, projection);
            frustum.prepare(eye.x, eye.y, eye.z);
        }
        int distance = game.options.getEffectiveRenderDistance();
        Entity.setViewScale(Math.clamp(distance / 8.0, 1, 2.5) * game.options.entityDistanceScaling().get());
        boolean cull = game.smartCull;
        var pos = camera.getBlockPosition();
        if (game.player.isSpectator() && level.getBlockState(pos).isSolidRender(level, pos)) cull = false;
        int atlas = game.getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS).getId();
        frame = new FrameInput(eye.x, eye.y, eye.z, tick, renderer.getTicks(), gameRenderer.getRenderDistance(),
                distance, level.getMinSection(), level.getMaxSection(), cull, matrix, projection, camera.rotation(),
                atlas, lightmap, game.options.mipmapLevels().get() > 0, game.sectionPath || game.sectionVisibility);
        sky = environment.sample(camera, gameRenderer, tick);
        var pose = new PoseStack();
        hooks.prepare(camera, light, pose, frustum, matrix, projection, frame, sky);
        entities.prepare(camera, frustum, delta, targets.outlines());
        blocks.prepare(camera, tick, targets.outlines());
        particles.prepare(camera, light, tick);
        overlay.prepare(camera, selection, delta, pose);
    }

    @Override public FrameInput frame() { return frame; }
    @Override public NativeTargets targets() { return targets; }
    @Override public WorldHooks hooks() { return hooks; }
    @Override public SkyState sky() { return sky; }
    @Override public WeatherInput weather() { return environment; }
    @Override public SectionInput sections() { return sections; }
    @Override public EntityBatch entities() { return entities; }
    @Override public BlockEntityBatch blockEntities() { return blocks; }
    @Override public ParticleBatch particles() { return particles; }
    @Override public OverlayInput overlays() { return overlay; }
}

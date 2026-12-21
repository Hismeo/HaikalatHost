package com.haikalat.host.minecraft.lifecycle;

import com.haikalat.host.bootstrap.WorldRendererGuard;
import com.haikalat.host.diagnostics.DrawCoverage;
import com.haikalat.host.minecraft.access.HostLevel;
import com.haikalat.host.minecraft.blaze3d.NativeTargets;
import com.haikalat.host.minecraft.blaze3d.ViewState;
import com.haikalat.host.minecraft.entity.BlockInput;
import com.haikalat.host.minecraft.entity.EntityInput;
import com.haikalat.host.minecraft.model.Items;
import com.haikalat.host.minecraft.model.Models;
import com.haikalat.host.minecraft.model.TextureKeys;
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
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.joml.Matrix4f;

/** Client sampling and extension endpoints for one world and resource generation. */
final class WorldView implements WorldSources {
    record Bindings(DeltaTracker delta, boolean selection, Camera camera, LightTexture light,
                    Frustum frustum, Matrix4f view, Matrix4f projection, HostLevel owner, GameRenderer gameRenderer) {
        void beginWorld() { owner.host$beginGeckoWorld(delta,selection,camera,gameRenderer,light,view,projection); }
        void endWorld() { owner.host$endGeckoWorld(delta,selection,camera,gameRenderer,light,view,projection); }
    }

    private final TextureKeys textures = new TextureKeys();
    private final Minecraft game;
    private final LevelRenderer renderer;
    private final ClientLevel level;
    private final NativeTargets targets;
    private final SectionCapture sections;
    private final EntityInput entities;
    private final BlockInput blocks;
    private final ParticleInput particles;
    private final OverlayData overlay;
    private final WorldHooks hooks;
    private final Environment environment;
    private Bindings active;

    WorldView(Minecraft game, LevelRenderer renderer, ClientLevel level, RenderBuffers buffers, DrawCoverage coverage) {
        this.game = game;
        this.renderer = renderer;
        this.level = level;
        targets = new NativeTargets(game, renderer, textures);
        var view = new ViewState(targets);
        environment = new Environment(game, textures, level);
        hooks = new WorldHooks(level, renderer, buffers, targets, view);
        sections = new SectionCapture(game, level, hooks.airDispatch());
        var models = new Models();
        var items = new Items(game, textures);
        var font = new WorldFont(game, targets.glyphs());
        var cracks = new Cracks(textures, ((HostLevel) renderer).host$destruction());
        entities = new EntityInput(game, textures, level, buffers, models, items, font, coverage);
        blocks = new BlockInput(game, textures, level, buffers, models, items, font, cracks, coverage.blocks);
        particles = new ParticleInput(game, textures, coverage.particles);
        overlay = new OverlayData(game, level, renderer, buffers, font, cracks);
    }

    Bindings bindings(DeltaTracker delta, boolean selection, Camera camera, GameRenderer gameRenderer, LightTexture light,
                      Matrix4f matrix, Matrix4f projection) {
        var frustum = renderer.getFrustum();
        if (frustum == null) {
            var eye = camera.getPosition();
            frustum = new Frustum(matrix, projection);
            frustum.prepare(eye.x, eye.y, eye.z);
        }
        return new Bindings(delta,selection,camera,light,frustum,matrix,projection,(HostLevel) renderer,gameRenderer);
    }

    // Adjacent column packets dirty overlapping neighborhoods. If the first
    // standard poll was cheap, fold at most one more batch into the same
    // light-map publication. Never wait for another packet.
    private void pollChunkLight() {
        boolean combine = WorldRendererGuard.bulkLighting() && level.getClass() == ClientLevel.class
                && !level.isLightUpdateQueueEmpty() && level.getLightEngine().getClass() == LevelLightEngine.class;
        long start = combine ? System.nanoTime() : 0;
        level.pollLightUpdates();
        if (combine && !level.isLightUpdateQueueEmpty() && System.nanoTime() - start < 500_000L)
            level.pollLightUpdates();
    }

    WorldInput collect(long ticket, long generation, WorldPage page, Bindings bindings) {
        var camera = bindings.camera();
        var gameRenderer = bindings.gameRenderer();
        float tick = bindings.delta().getGameTimeDeltaPartialTick(false);
        game.getBlockEntityRenderDispatcher().prepare(level, camera, game.hitResult);
        game.getEntityRenderDispatcher().prepare(level, camera, game.crosshairPickEntity);
        pollChunkLight();
        level.getChunkSource().getLightEngine().runLightUpdates();
        var eye = camera.getPosition();
        int distance = game.options.getEffectiveRenderDistance();
        Entity.setViewScale(Math.clamp(distance / 8.0, 1, 2.5) * game.options.entityDistanceScaling().get());
        boolean cull = game.smartCull;
        var pos = camera.getBlockPosition();
        if (game.player.isSpectator() && level.getBlockState(pos).isSolidRender(level, pos)) cull = false;
        page.camera(bindings.view(), bindings.projection(), camera.rotation());
        var frame = new FrameInput(eye.x, eye.y, eye.z, tick, renderer.getTicks(), gameRenderer.getRenderDistance(),
                distance, level.getMinSection(), level.getMaxSection(), cull, page.view, page.projection, page.rotation,
                textures.key(InventoryMenu.BLOCK_ATLAS), TextureKeys.LIGHTMAP, game.options.mipmapLevels().get() > 0,
                game.sectionPath || game.sectionVisibility);
        return new WorldInput(ticket, generation, frame, environment.sample(camera, gameRenderer, tick, page.colors));
    }

    void activate(Bindings b, WorldInput input, int lightmap) {
        active = b;
        var frame = input.frame();
        targets.lightmap(lightmap);
        environment.position(frame.x(), frame.z(), frame.radius());
        var pose = new PoseStack();
        hooks.prepare(b.camera(), b.light(), pose, b.frustum(), b.view(), b.projection(), frame, input.sky());
        entities.prepare(b.camera(), b.frustum(), b.delta(), targets.outlines());
        blocks.prepare(b.camera(), frame.tick(), targets.outlines());
        particles.prepare(b.camera(), b.light(), frame.tick());
        overlay.prepare(b.camera(), b.selection(), b.delta(), pose);
    }

    void release() {
        active = null;
        hooks.release();
        entities.release();
        blocks.release();
        particles.release();
        overlay.release();
        targets.glyphs().endFrame();
        targets.lightmap(0);
    }

    @Override public FrameInput refresh(FrameInput frame) {
        return frame.refresh(active.view(), active.projection(), active.camera().rotation());
    }

    NativeTargets targets() { return targets; }
    WorldHooks hooks() { return hooks; }
    @Override public WeatherInput weather() { return environment; }
    @Override public SectionInput sections() { return sections; }
    @Override public EntityBatch entities() { return entities; }
    @Override public BlockEntityBatch blockEntities() { return blocks; }
    @Override public ParticleBatch particles() { return particles; }
    @Override public OverlayInput overlays() { return overlay; }
}

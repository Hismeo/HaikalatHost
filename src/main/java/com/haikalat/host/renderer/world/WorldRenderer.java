package com.haikalat.host.renderer.world;

import com.haikalat.host.frontend.scene.LightUpdates;
import com.haikalat.host.integration.ClientRenderRuntime;
import com.haikalat.host.mixin.WorldRendererAccess;
import com.haikalat.host.renderer.terrain.WorldTerrain;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexMultiConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

import java.util.SortedSet;

import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;

/**
 * One render-thread owner per LevelRenderer. FrameCoordinator admits only a single active view.
 * Calls into installed renderers stay synchronous so stage listeners see the right framebuffer,
 * model-view stack and pending shared batches. GameRenderer still owns AFTER_LEVEL.
 */
public final class WorldRenderer implements WorldPass.View {
    private final Minecraft game;
    private final LevelRenderer renderer;
    private final ClientRenderRuntime runtime;
    private final WorldRendererAccess access;
    private final WorldTerrain terrain;
    private final WorldSectionUpdater sections = new WorldSectionUpdater();
    private final LightUpdates lighting = new LightUpdates();
    private final RenderBuffers buffers;
    private final EntityRenderDispatcher entities;
    private final BlockEntityRenderDispatcher blocks;
    private final Runnable skyFog = this::setupSkyFog;

    private ClientLevel level;
    private Camera camera;
    private GameRenderer gameRenderer;
    private LightTexture light;
    private Matrix4f view, projection;
    private DeltaTracker time;
    private TickRateManager ticks;
    private ProfilerFiller profiler;
    private Frustum frustum;
    private Vec3 eye;
    private Matrix4fStack modelView;
    private PoseStack poses;
    private MultiBufferSource.BufferSource batch;
    private boolean captured, renderOutline, foggy, outlineEffect, separate;
    private float distance, partial;

    public WorldRenderer(Minecraft game, LevelRenderer renderer, ClientRenderRuntime runtime) {
        this.game = game;
        this.renderer = renderer;
        this.runtime = runtime;
        access = (WorldRendererAccess) renderer;
        terrain = (WorldTerrain) renderer;
        buffers = access.haikalatHost$buffers();
        entities = access.haikalatHost$entities();
        blocks = access.haikalatHost$blockEntities();
    }

    public void close() {
        sections.close();
        lighting.report();
    }

    public void render(DeltaTracker time, boolean outline, Camera camera, GameRenderer gameRenderer,
                       LightTexture light, Matrix4f view, Matrix4f projection) {
        this.time = time;
        this.camera = camera;
        this.gameRenderer = gameRenderer;
        this.light = light;
        this.view = view;
        this.projection = projection;
        renderOutline = outline;
        try {
            WorldPass.render(this);
        } finally {
            try {
                if (modelView != null) {
                    modelView.popMatrix();
                    RenderSystem.applyModelViewMatrix();
                }
                RenderSystem.depthMask(true);
                RenderSystem.disableBlend();
                FogRenderer.setupNoFog();
            } finally {
                // Never retain a world, a mod's view matrices or a mutable pose stack between views.
                this.time = null;
                this.camera = null;
                this.gameRenderer = null;
                this.light = null;
                this.view = this.projection = null;
                level = null;
                ticks = null;
                profiler = null;
                frustum = null;
                eye = null;
                modelView = null;
                poses = null;
                batch = null;
            }
        }
    }

    @Override public boolean hasTransparencyChain() {
        return separate = access.haikalatHost$transparency() != null;
    }

    @Override public void issue(WorldPass pass) {
        switch (pass) {
            case PREPARE -> prepare();
            case SKY -> sky();
            case VISIBILITY -> {
                profiler.popPush("terrain_setup");
                access.haikalatHost$setup(camera, frustum, captured, game.player.isSpectator());
            }
            case BUILD -> {
                profiler.popPush("compile_sections");
                if (!sections.update(game, renderer, level, camera, terrain, runtime)) {
                    runtime.releaseSectionSchedule();
                    access.haikalatHost$compile(camera);
                }
            }
            case SOLID -> {
                profiler.popPush("terrain");
                layer(RenderType.solid());
            }
            case MIPPED -> {
                var atlas = game.getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS);
                atlas.setBlurMipmap(false, game.options.mipmapLevels().get() > 0);
                try {
                    layer(RenderType.cutoutMipped());
                } finally {
                    atlas.restoreLastBlurMipmap();
                }
            }
            case CUTOUT -> layer(RenderType.cutout());
            case ENTITIES -> entities();
            case BLOCK_ENTITIES -> blockEntities();
            case DAMAGE -> damage();
            case OVERLAYS -> overlays();
            case SOLID_PARTICLES -> {
                profiler.popPush("solid_particles");
                game.particleEngine.render(light, camera, partial, frustum, type -> !type.isTranslucent());
            }
            case TRANSLUCENT -> {
                var target = renderer.getTranslucentTarget();
                if (separate) copyDepth(target);
                profiler.popPush("translucent");
                if (!separate && target != null) target.clear(Minecraft.ON_OSX);
                layer(RenderType.translucent());
            }
            case FLUSH -> {
                batch.endBatch(RenderType.lines());
                batch.endBatch();
            }
            case TRIPWIRE -> {
                profiler.popPush("string");
                layer(RenderType.tripwire());
            }
            case PARTICLES -> particles();
            case CLOUDS -> clouds();
            case WEATHER -> weather();
            case DEBUG -> {
                access.haikalatHost$debug(poses, batch, camera);
                batch.endLastBatch();
            }
        }
    }

    private void prepare() {
        level = access.haikalatHost$level();
        ticks = game.level.tickRateManager();
        partial = time.getGameTimeDeltaPartialTick(false);
        RenderSystem.setShaderGameTime(level.getGameTime(), partial);
        blocks.prepare(level, camera, game.hitResult);
        entities.prepare(level, camera, game.crosshairPickEntity);
        profiler = level.getProfiler();
        sections.releaseBuilders(renderer);
        lighting.update(level, access.haikalatHost$viewArea(), profiler);
        eye = camera.getPosition();
        profiler.popPush("culling");
        captured = access.haikalatHost$capturedFrustum() != null;
        frustum = renderer.getFrustum();
        if (captured) {
            var pos = access.haikalatHost$frustumPos();
            frustum.prepare(pos.x, pos.y, pos.z);
        }
        game.getProfiler().popPush("captureFrustum");
        if (access.haikalatHost$captureRequested()) {
            access.haikalatHost$capture(view, projection, eye.x, eye.y, eye.z,
                    captured ? new Frustum(view, projection) : frustum);
            access.haikalatHost$setCaptureRequested(false);
        }
    }

    private void sky() {
        profiler.popPush("clear");
        FogRenderer.setupColor(camera, partial, game.level, game.options.getEffectiveRenderDistance(),
                gameRenderer.getDarkenWorldAmount(partial));
        FogRenderer.levelFogColor();
        RenderSystem.clear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
        distance = gameRenderer.getRenderDistance();
        foggy = game.level.effects().isFoggyAt(Mth.floor(eye.x), Mth.floor(eye.y))
                || game.gui.getBossOverlay().shouldCreateWorldFog();
        setupSkyFog();
        profiler.popPush("sky");
        RenderSystem.setShader(GameRenderer::getPositionShader);
        renderer.renderSky(view, projection, partial, camera, foggy, skyFog);
        event(Stage.AFTER_SKY);
        profiler.popPush("fog");
        FogRenderer.setupFog(camera, FogRenderer.FogMode.FOG_TERRAIN, Math.max(distance, 32f), foggy, partial);
    }

    private void setupSkyFog() {
        FogRenderer.setupFog(camera, FogRenderer.FogMode.FOG_SKY, distance, foggy, partial);
    }

    private void event(Stage stage) {
        ClientHooks.dispatchRenderStage(stage, renderer, poses, view, projection, renderer.getTicks(), camera, frustum);
    }

    private void layer(RenderType type) {
        if (!runtime.drawTerrain(game, type, terrain, eye.x, eye.y, eye.z, view, projection)) {
            access.haikalatHost$layer(type, eye.x, eye.y, eye.z, view, projection);
        }
    }

    private void copyDepth(RenderTarget target) {
        target.clear(Minecraft.ON_OSX);
        target.copyDepthFrom(game.getMainRenderTarget());
    }

    private void entities() {
        if (level.effects().constantAmbientLight()) Lighting.setupNetherLevel();
        else Lighting.setupLevel();
        profiler.popPush("entities");
        int rendered = 0;
        access.haikalatHost$setRendered(0);
        access.haikalatHost$setCulled(0);
        var items = renderer.getItemEntityTarget();
        if (items != null) {
            copyDepth(items);
            game.getMainRenderTarget().bindWrite(false);
        }
        var weather = renderer.getWeatherTarget();
        if (weather != null) weather.clear(Minecraft.ON_OSX);
        if (renderer.shouldShowEntityOutlines()) {
            renderer.entityTarget().clear(Minecraft.ON_OSX);
            game.getMainRenderTarget().bindWrite(false);
        }

        modelView = RenderSystem.getModelViewStack().pushMatrix();
        modelView.mul(view);
        RenderSystem.applyModelViewMatrix();
        outlineEffect = false;
        poses = new PoseStack();
        batch = buffers.bufferSource();
        for (Entity entity : level.entitiesForRendering()) {
            if (!visible(entity)) continue;
            access.haikalatHost$setRendered(++rendered);
            if (entity.tickCount == 0) {
                entity.xOld = entity.getX();
                entity.yOld = entity.getY();
                entity.zOld = entity.getZ();
            }
            var output = output(entity);
            float delta = time.getGameTimeDeltaPartialTick(!ticks.isEntityFrozen(entity));
            access.haikalatHost$entity(entity, eye.x, eye.y, eye.z, delta, poses, output);
        }
        batch.endLastBatch();
        access.haikalatHost$checkPoses(poses);
        var atlas = InventoryMenu.BLOCK_ATLAS;
        batch.endBatch(RenderType.entitySolid(atlas));
        batch.endBatch(RenderType.entityCutout(atlas));
        batch.endBatch(RenderType.entityCutoutNoCull(atlas));
        batch.endBatch(RenderType.entitySmoothCutout(atlas));
        event(Stage.AFTER_ENTITIES);
    }

    private boolean visible(Entity entity) {
        if (!entities.shouldRender(entity, frustum, eye.x, eye.y, eye.z) && !entity.hasIndirectPassenger(game.player))
            return false;
        var pos = entity.blockPosition();
        if (!level.isOutsideBuildHeight(pos.getY()) && !renderer.isSectionCompiled(pos)) return false;
        if (entity == camera.getEntity())
            return camera.isDetached() || entity instanceof LivingEntity living && living.isSleeping();
        return !(entity instanceof LocalPlayer) || entity == game.player && !game.player.isSpectator();
    }

    private MultiBufferSource output(Entity entity) {
        if (renderer.shouldShowEntityOutlines()) {
            if (game.shouldEntityAppearGlowing(entity)) {
                outlineEffect = true;
                var outline = buffers.outlineBufferSource();
                int rgb = entity.getTeamColor();
                outline.setColor(FastColor.ARGB32.red(rgb), FastColor.ARGB32.green(rgb), FastColor.ARGB32.blue(rgb), 255);
                return outline;
            }
            if (entity.hasCustomOutlineRendering(game.player)) outlineEffect = true;
        }
        return batch;
    }

    private void blockEntities() {
        profiler.popPush("blockentities");
        // Only section-local block entities receive crumbling overlays.
        for (var section : terrain.haikalatHost$visibleSections()) {
            var list = section.getCompiled().getRenderableBlockEntities();
            if (!list.isEmpty()) for (var block : list) blockEntity(block, true);
        }
        var global = access.haikalatHost$globalEntities();
        synchronized (global) {
            for (var block : global) blockEntity(block, false);
        }
        access.haikalatHost$checkPoses(poses);
        batch.endBatch(RenderType.solid());
        batch.endBatch(RenderType.endPortal());
        batch.endBatch(RenderType.endGateway());
        batch.endBatch(Sheets.solidBlockSheet());
        batch.endBatch(Sheets.cutoutBlockSheet());
        batch.endBatch(Sheets.bedSheet());
        batch.endBatch(Sheets.shulkerBoxSheet());
        batch.endBatch(Sheets.signSheet());
        batch.endBatch(Sheets.hangingSignSheet());
        batch.endBatch(Sheets.chestSheet());
        buffers.outlineBufferSource().endOutlineBatch();
        if (access.haikalatHost$outlineRequested()) {
            outlineEffect |= renderer.shouldShowEntityOutlines();
            access.haikalatHost$setOutlineRequested(false);
        }
        if (outlineEffect) {
            access.haikalatHost$entityEffect().process(time.getGameTimeDeltaTicks());
            game.getMainRenderTarget().bindWrite(false);
        }
        event(Stage.AFTER_BLOCK_ENTITIES);
    }

    private void blockEntity(BlockEntity block, boolean local) {
        if (!ClientHooks.isBlockEntityRendererVisible(blocks, block, frustum)) return;
        var pos = block.getBlockPos();
        poses.pushPose();
        try {
            poses.translate(pos.getX() - eye.x, pos.getY() - eye.y, pos.getZ() - eye.z);
            int stage = local ? damageStage(access.haikalatHost$damage().get(pos.asLong())) : -1;
            var output = stage >= 0 ? withDamage(batch, decal(stage)) : batch;
            if (renderer.shouldShowEntityOutlines() && block.hasCustomOutlineRendering(game.player)) outlineEffect = true;
            blocks.render(block, partial, poses, output);
        } finally {
            poses.popPose();
        }
    }

    private static MultiBufferSource withDamage(MultiBufferSource output, VertexConsumer overlay) {
        return type -> {
            var base = output.getBuffer(type);
            return type.affectsCrumbling() ? VertexMultiConsumer.create(overlay, base) : base;
        };
    }

    private static int damageStage(SortedSet<BlockDestructionProgress> entries) {
        return entries == null || entries.isEmpty() ? -1 : entries.last().getProgress();
    }

    private VertexConsumer decal(int stage) {
        var layer = buffers.crumblingBufferSource().getBuffer(ModelBakery.DESTROY_TYPES.get(stage));
        return new SheetedDecalTextureGenerator(layer, poses.last(), 1.0f);
    }

    private void damage() {
        profiler.popPush("destroyProgress");
        for (var entry : access.haikalatHost$damage().long2ObjectEntrySet()) {
            var pos = BlockPos.of(entry.getLongKey());
            double x = pos.getX() - eye.x, y = pos.getY() - eye.y, z = pos.getZ() - eye.z;
            if (x * x + y * y + z * z > 32 * 32) continue;
            int stage = damageStage(entry.getValue());
            if (stage < 0) continue;
            poses.pushPose();
            try {
                poses.translate(x, y, z);
                var overlay = decal(stage);
                var data = level.getModelData(pos);
                game.getBlockRenderer().renderBreakingTexture(level.getBlockState(pos), pos, level, poses, overlay, data);
            } finally {
                poses.popPose();
            }
        }
        access.haikalatHost$checkPoses(poses);
    }

    private void overlays() {
        var hit = game.hitResult;
        if (renderOutline && hit != null && hit.getType() == HitResult.Type.BLOCK) {
            profiler.popPush("outline");
            var pos = ((BlockHitResult) hit).getBlockPos();
            var state = level.getBlockState(pos);
            if (!ClientHooks.onDrawHighlight(renderer, camera, hit, time, poses, batch)
                    && !state.isAir() && level.getWorldBorder().isWithinBounds(pos)) {
                access.haikalatHost$hit(poses, batch.getBuffer(RenderType.lines()), camera.getEntity(),
                        eye.x, eye.y, eye.z, pos, state);
            }
        } else if (hit != null && hit.getType() == HitResult.Type.ENTITY) {
            ClientHooks.onDrawHighlight(renderer, camera, hit, time, poses, batch);
        }

        game.debugRenderer.render(poses, batch, eye.x, eye.y, eye.z);
        batch.endLastBatch();
        batch.endBatch(Sheets.translucentCullBlockSheet());
        batch.endBatch(Sheets.bannerSheet());
        batch.endBatch(Sheets.shieldSheet());
        batch.endBatch(RenderType.armorEntityGlint());
        batch.endBatch(RenderType.glint());
        batch.endBatch(RenderType.glintTranslucent());
        batch.endBatch(RenderType.entityGlint());
        batch.endBatch(RenderType.entityGlintDirect());
        batch.endBatch(RenderType.waterMask());
        buffers.crumblingBufferSource().endBatch();
    }

    private void particles() {
        if (separate) {
            copyDepth(renderer.getParticlesTarget());
            RenderStateShard.PARTICLES_TARGET.setupRenderState();
        }
        try {
            profiler.popPush("particles");
            game.particleEngine.render(light, camera, partial, frustum, separate ? type -> true : type -> type.isTranslucent());
            event(Stage.AFTER_PARTICLES);
        } finally {
            if (separate) RenderStateShard.PARTICLES_TARGET.clearRenderState();
        }
    }

    private void clouds() {
        if (game.options.getCloudsType() == CloudStatus.OFF) return;
        if (access.haikalatHost$transparency() != null) renderer.getCloudsTarget().clear(Minecraft.ON_OSX);
        profiler.popPush("clouds");
        renderer.renderClouds(poses, view, projection, partial, eye.x, eye.y, eye.z);
    }

    private void weather() {
        boolean offscreen = access.haikalatHost$transparency() != null;
        if (offscreen) RenderStateShard.WEATHER_TARGET.setupRenderState();
        else RenderSystem.depthMask(false);
        try {
            profiler.popPush("weather");
            access.haikalatHost$weather(light, partial, eye.x, eye.y, eye.z);
            event(Stage.AFTER_WEATHER);
            access.haikalatHost$border(camera);
        } finally {
            if (offscreen) RenderStateShard.WEATHER_TARGET.clearRenderState();
            else RenderSystem.depthMask(true);
        }
        if (offscreen) {
            var chain = access.haikalatHost$transparency();
            if (chain != null) chain.process(time.getGameTimeDeltaTicks());
            game.getMainRenderTarget().bindWrite(false);
        }
    }
}

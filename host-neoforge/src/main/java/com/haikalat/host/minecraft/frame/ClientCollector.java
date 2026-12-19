package com.haikalat.host.minecraft.frame;

import com.haikalat.host.minecraft.access.HudAccess;
import com.haikalat.host.minecraft.access.LayerAccess;
import com.haikalat.host.renderer.api.frame.FrameCollector;
import com.haikalat.host.renderer.api.frame.FrameData.*;
import com.haikalat.host.renderer.api.input.WorldInput;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.client.ClientHooks;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Samples the client and updates its camera. No render target, shader, vertex submission or swap. */
final class ClientCollector implements FrameCollector {
    private final FrameValues values;
    private final Minecraft client;
    private final LightmapSampler lights = new LightmapSampler();
    private WorldInput pending;

    ClientCollector(FrameValues values) {
        this.values = values;
        client = values.client;
    }

    @Override public void movement() {
        var profiler = client.getProfiler();
        profiler.push("mouse");
        try {
            client.mouseHandler.handleAccumulatedMovement();
        } finally {
            profiler.pop();
        }
    }

    @Override public void focus(long nowMs, boolean pause) {
        if (pause) client.pauseGame(false);
        else values.gameAccess.host$lastActive(nowMs);
    }

    @Override public boolean enabled() { return !client.noRender; }

    @Override public Focus focus() {
        boolean inactive = !client.isWindowActive() && client.options.pauseOnLostFocus
                && (!client.options.touchscreen().get() || !client.mouseHandler.isRightPressed());
        return new Focus(inactive, Util.getMillis(), values.gameAccess.host$lastActive());
    }

    @Override public Scene scene() {
        var window = client.getWindow();
        var mouse = client.mouseHandler;
        var delta = values.delta;
        int mouseX = (int) (mouse.xpos() * window.getGuiScaledWidth() / window.getScreenWidth());
        int mouseY = (int) (mouse.ypos() * window.getGuiScaledHeight() / window.getScreenHeight());
        return new Scene(enabled(), client.isGameLoadFinished(), hasLevel(), window.getWidth(), window.getHeight(),
                mouseX, mouseY, delta.getGameTimeDeltaPartialTick(true), delta.getGameTimeDeltaPartialTick(false),
                delta.getGameTimeDeltaTicks());
    }

    @Override public Lighting lighting(float partial, int[] rgba) {
        return lights.sample(client, values.renderer.lightTexture(), partial, rgba);
    }

    @Override public View camera(Scene scene) {
        if (client.getCameraEntity() == null) client.setCameraEntity(client.player);
        float partial = scene.partial();
        values.renderer.pick(partial);
        var profiler = client.getProfiler();
        profiler.push("center");
        try {
            boolean outline = values.gameAccess.host$outline();
            profiler.popPush("camera");
            setupCamera(partial);

            var camera = values.camera;
            double fov = values.gameAccess.host$fov(camera, partial, true);
            var projection = worldProjection(fov, partial);
            var view = new Matrix4f().rotation(camera.rotation().conjugate(new Quaternionf()));
            var culling = values.renderer.getProjectionMatrix(Math.max(fov, client.options.fov().get()));
            client.levelRenderer.prepareCullFrustum(camera.getPosition(), view, culling);
            values.nativeView = view;
            values.nativeProjection = projection;
            return new View(outline, new Matrix4f(projection), client.level.getGameTime());
        } finally {
            profiler.pop();
        }
    }

    private void setupCamera(float partial) {
        var entity = client.getCameraEntity();
        if (entity == null) entity = client.player;
        var type = client.options.getCameraType();
        values.camera.setup(client.level, entity, !type.isFirstPerson(), type.isMirrored(),
                client.level.tickRateManager().isEntityFrozen(entity) ? 1 : partial);
        values.gameAccess.host$distance(client.options.getEffectiveRenderDistance() * 16);
    }

    private Matrix4f worldProjection(double fov, float partial) {
        var projection = values.renderer.getProjectionMatrix(fov);
        var motion = new PoseStack();
        bob(motion, values.camera.getPartialTickTime());
        projection.mul(motion.last().pose());
        float scale = client.options.screenEffectScale().get().floatValue();
        float intensity = spinning(client.player, partial) * scale * scale;
        if (intensity > 0) distort(projection, intensity, partial);
        return projection;
    }

    private void bob(PoseStack pose, float partial) {
        values.gameAccess.host$hurt(pose, partial);
        if (client.options.bobView().get()) values.gameAccess.host$bob(pose, partial);
    }

    private static float spinning(LocalPlayer player, float partial) {
        return Mth.lerp(partial, player.oSpinningEffectIntensity, player.spinningEffectIntensity);
    }

    private void distort(Matrix4f projection, float strength, float partial) {
        int speed = client.player.hasEffect(MobEffects.CONFUSION) ? 7 : 20;
        float factor = 5f / (strength * strength + 5f) - strength * 0.04f;
        float angle = (values.gameAccess.host$confusionTick() + partial) * speed * (float) (Math.PI / 180);
        var axis = new Vector3f(0, Mth.SQRT_OF_TWO / 2, Mth.SQRT_OF_TWO / 2);
        projection.rotate(angle, axis).scale(1f / (factor * factor), 1, 1).rotate(-angle, axis);
    }

    @Override public WorldInput world(View view) {
        pending = values.world.collect(client, client.levelRenderer, client.renderBuffers(), values.delta,
                view.outline(), values.camera, values.renderer, values.renderer.lightTexture(),
                values.nativeView, values.nativeProjection);
        return pending;
    }

    @Override public int levelTicks() {
        values.frustum = client.levelRenderer.getFrustum();
        return client.levelRenderer.getTicks();
    }

    @Override public HandMode handMode() {
        if (!values.gameAccess.host$renderHand()) return HandMode.NONE;
        return values.renderer.isPanoramicMode() ? HandMode.PANORAMA : HandMode.VISIBLE;
    }

    @Override public boolean firstPerson() { return client.options.getCameraType().isFirstPerson(); }

    @Override public Hands hands(Scene scene) {
        float partial = scene.partial();
        double fov = values.gameAccess.host$fov(values.camera, partial, false);
        var projection = values.renderer.getProjectionMatrix(fov);
        var view = new Matrix4f(values.nativeView);
        var pose = new PoseStack();
        pose.mulPose(view.invert(new Matrix4f()));
        bob(pose, partial);

        boolean awake = !(client.getCameraEntity() instanceof LivingEntity living && living.isSleeping());
        if (!firstPerson() || !awake || client.options.hideGui || client.gameMode.getPlayerMode() == GameType.SPECTATOR) {
            return new Hands(view, projection, pose.last().pose(), pose.last().normal(),
                    awake, 0, 0, false, false, 0, 0);
        }

        LocalPlayer player = client.player;
        values.player = player;
        int light = client.getEntityRenderDispatcher().getPackedLightCoords(player, partial);
        boolean swingOff = player.swingingArm == InteractionHand.OFF_HAND;
        float swing = player.getAttackAnim(partial);
        float pitch = Mth.lerp(partial, player.xRotO, player.getXRot());
        float pitchBob = (player.getViewXRot(partial) - Mth.lerp(partial, player.xBobO, player.xBob)) * 0.1f;
        float yawBob = (player.getViewYRot(partial) - Mth.lerp(partial, player.yBobO, player.yBob)) * 0.1f;
        Side only = singleHand(player);
        pose.mulPose(Axis.XP.rotationDegrees(pitchBob));
        pose.mulPose(Axis.YP.rotationDegrees(yawBob));
        return new Hands(view, projection, pose.last().pose(), pose.last().normal(), true, light, pitch,
                only != Side.OFF, only != Side.MAIN, swingOff ? 0 : swing, swingOff ? swing : 0);
    }

    @Override public Arm arm(Side side, float swing, float partial) {
        refreshItem(side);
        var items = values.handAccess;
        float height = side == Side.MAIN
                ? Mth.lerp(partial, items.host$previousMain(), items.host$mainHeight())
                : Mth.lerp(partial, items.host$previousOff(), items.host$offHeight());
        return new Arm(side, swing, 1 - height);
    }

    @Override public void refreshItem(Side side) {
        values.item = side == Side.MAIN ? values.handAccess.host$main() : values.handAccess.host$off();
    }

    /** Null means both hands are visible. Bow use and charged crossbows can hide the other hand. */
    private static Side singleHand(LocalPlayer player) {
        var main = player.getMainHandItem();
        var off = player.getOffhandItem();
        if (!bow(main) && !bow(off)) return null;
        if (!player.isUsingItem()) return charged(main) ? Side.MAIN : null;
        boolean usingMain = player.getUsedItemHand() == InteractionHand.MAIN_HAND;
        if (bow(player.getUseItem())) return usingMain ? Side.MAIN : Side.OFF;
        return usingMain && charged(off) ? Side.MAIN : null;
    }

    private static boolean bow(ItemStack item) { return item.is(Items.BOW) || item.is(Items.CROSSBOW); }
    private static boolean charged(ItemStack item) { return item.is(Items.CROSSBOW) && CrossbowItem.isCharged(item); }

    @Override public boolean postEffect() {
        values.effect = values.gameAccess.host$effectActive() ? values.renderer.currentEffect() : null;
        return values.effect != null;
    }

    @Override public Ui ui() {
        var window = client.getWindow();
        return new Ui((float) (window.getWidth() / window.getGuiScale()),
                (float) (window.getHeight() / window.getGuiScale()), ClientHooks.getGuiFarPlane());
    }

    @Override public boolean hasLevel() { return client.level != null; }

    @Override public Hud hud(Scene scene) {
        float intensity = 0;
        var player = client.player;
        if (player != null && player.hasEffect(MobEffects.CONFUSION)) {
            float scale = client.options.screenEffectScale().get().floatValue();
            if (scale < 1) intensity = spinning(player, scene.uiPartial()) * (1 - scale);
        }
        return new Hud(intensity, !client.options.hideGui);
    }

    @Override public int layers() {
        var manager = ((HudAccess) client.gui).host$manager();
        values.layers = ((LayerAccess) manager).host$layers();
        return values.layers.size();
    }

    @Override public void layer(int index) { values.layer = values.layers.get(index); }

    @Override public Surface surface(boolean loaded) {
        values.overlay = client.getOverlay();
        if (values.overlay != null) return Surface.OVERLAY;
        values.screen = loaded ? client.screen : null;
        return values.screen == null ? Surface.NONE : Surface.SCREEN;
    }

    @Override public boolean narration() {
        values.screen = client.screen;
        return values.screen != null;
    }

    @Override public boolean pie() {
        values.profile = values.timing.host$profile();
        return values.profile != null;
    }

    @Override public Present present() {
        var window = client.getWindow();
        return new Present(window.getWidth(), window.getHeight());
    }

    @Override public void frameTime(long startNs) {
        values.timing.host$frameTime(Util.getNanos() - startNs);
    }

    @Override public void release() {
        if (pending != null) values.world.discard(pending);
        pending = null;
        values.clear();
    }
}

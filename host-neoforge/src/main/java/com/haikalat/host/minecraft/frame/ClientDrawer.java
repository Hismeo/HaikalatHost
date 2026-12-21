package com.haikalat.host.minecraft.frame;

import com.haikalat.host.bootstrap.FrameGuard;
import com.haikalat.host.minecraft.blaze3d.ViewState;
import com.haikalat.host.minecraft.neoforge.stage.StageDelivery;
import com.haikalat.host.renderer.api.frame.FrameData.*;
import com.haikalat.host.renderer.api.frame.FrameDrawer;
import com.haikalat.host.renderer.api.frame.FrameWindow;
import com.haikalat.host.renderer.api.input.WorldInput;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.TimerQuery;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.ScreenEffectRenderer;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.InteractionHand;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.gui.GuiLayerManager;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;

import java.nio.IntBuffer;
import java.util.ArrayList;

import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;

/** Executes the client-thread draws, callbacks and presentation selected by the frame layout. */
final class ClientDrawer implements FrameDrawer {
    private static final int HUD_BASE_HEIGHT = 39;

    private final FrameValues values;
    private final Minecraft client;
    private final FrameTarget target;
    private final GuiLayout layout;
    private final ClientWindow window;
    private final MultiBufferSource.BufferSource buffers;
    private GuiGraphics graphics;
    private ProfilerFiller profiler;
    private boolean levelProfile;
    private boolean renderProfile;
    private boolean modelPushed;
    private boolean lightEnabled;

    ClientDrawer(FrameValues values) {
        this.values = values;
        client = values.client;
        layout = new GuiLayout(client);
        buffers = client.renderBuffers().bufferSource();
        target = new FrameTarget(client);
        window = new ClientWindow(client.getWindow());
    }

    @Override public void begin() {
        profiler = client.getProfiler();
        renderProfile = true;
        RenderSystem.clear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
        client.getMainRenderTarget().bindWrite(true);
        FogRenderer.setupNoFog();
        profiler.push("display");
        RenderSystem.enableCull();
        profiler.pop();
    }

    @Override public void pre() {
        ClientHooks.fireRenderFramePre(values.delta);
        target.verify();
        profiler.popPush("gameRenderer");
    }

    @Override public void viewport(Scene scene) {
        RenderSystem.viewport(0, 0, scene.width(), scene.height());
    }

    @Override public void beginLevel() {
        profiler.push("level");
        levelProfile = true;
    }

    @Override public void uploadLight(IntBuffer rgba) {
        var map = values.renderer.lightTexture();
        var pixels = map.lightTexture.getPixels();
        for (int i = 0; i < 256; i++) pixels.setPixelRGBA(i & 15, i >>> 4, rgba.get(i));
        map.lightTexture.upload();
    }

    @Override public void externalLight(float partial) {
        values.renderer.lightTexture().updateLightTexture(partial);
        target.verify();
    }

    @Override public void project(View view) {
        target.verify();
        RenderSystem.setProjectionMatrix(view.projection(), VertexSorting.DISTANCE_TO_ORIGIN);
    }

    @Override public int lightmap(long worldTime, float partial) {
        return ViewState.prepare(values.renderer.lightTexture(), worldTime, partial);
    }

    @Override public void world(WorldInput input, int lightmap) {
        values.world.draw(client.levelRenderer, input, lightmap);
    }

    @Override public void afterLevel(int ticks) {
        var renderer = client.levelRenderer;
        profiler.push("neoforge_render_last");
        try {
            ClientHooks.dispatchRenderStage(RenderLevelStageEvent.Stage.AFTER_LEVEL, renderer, null,
                    values.nativeView, values.nativeProjection, ticks, values.camera, values.frustum);
        } finally {
            profiler.pop();
        }
        target.resumeWorld(values.nativeProjection);
    }

    @Override public void clearDepth() {
        RenderSystem.clear(GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
    }

    @Override public void beginHands(Hands hands) {
        profiler.push("hand");
        target.resumeWorld(hands.projection());
        values.pose = new PoseStack();
        values.pose.pushPose();
        values.pose.last().pose().set(hands.pose());
        values.pose.last().normal().set(hands.normal());
        RenderSystem.getModelViewStack().pushMatrix().mul(hands.view());
        modelPushed = true;
        RenderSystem.applyModelViewMatrix();
        if (hands.items()) {
            values.renderer.lightTexture().turnOnLightLayer();
            lightEnabled = true;
        }
    }

    private static InteractionHand hand(Arm arm) {
        return arm.side() == Side.MAIN ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
    }

    @Override public boolean handEvent(Arm arm, Hands hands, Scene scene) {
        boolean cancelled = ClientHooks.renderSpecificFirstPersonHand(hand(arm), values.pose, buffers, hands.light(),
                scene.partial(), hands.pitch(), arm.swing(), arm.equip(), values.item);
        target.resumeWorld(hands.projection());
        return !cancelled;
    }

    @Override public void arm(Arm arm, Hands hands, Scene scene) {
        values.handAccess.host$arm(values.player, scene.partial(), hands.pitch(), hand(arm), arm.swing(),
                values.item, arm.equip(), values.pose, buffers, hands.light());
        target.resumeWorld(hands.projection());
    }

    @Override public void endHands(Hands hands) {
        try {
            if (hands.items()) buffers.endBatch();
        } finally {
            finishPose();
            values.pose.popPose();
            profiler.pop();
        }
    }

    @Override public void screenEffects() {
        ScreenEffectRenderer.renderScreenEffect(client, values.pose);
        target.verify();
    }

    @Override public void screenshot() { values.gameAccess.host$screenshot(); }
    @Override public void outlines() { client.levelRenderer.doEntityOutline(); }

    @Override public void postEffect(float delta) {
        RenderSystem.disableBlend();
        RenderSystem.disableDepthTest();
        RenderSystem.resetTextureMatrix();
        values.effect.process(delta);
    }

    @Override public void beginUi(Ui ui) {
        if (levelProfile) {
            client.getMainRenderTarget().bindWrite(true);
            profiler.pop();
            levelProfile = false;
        }
        clearDepth();
        target.ui(new Matrix4f().setOrtho(0, ui.width(), ui.height(), 0, 1000, ui.farPlane()));
        RenderSystem.getModelViewStack().pushMatrix().translation(0, 0, 10000f - ui.farPlane());
        modelPushed = true;
        RenderSystem.applyModelViewMatrix();
        Lighting.setupFor3DItems();
        graphics = new GuiGraphics(client, buffers);
        if (graphics instanceof GuiAccess access) access.host$layout(layout);
    }

    @Override public void beginHud(Hud hud, float partial) {
        profiler.push("gui");
        if (hud.confusion() > 0) values.gameAccess.host$confusion(graphics, hud.confusion());
        if (hud.activation()) values.gameAccess.host$activation(graphics, partial);
        RenderSystem.enableDepthTest();
        client.gui.leftHeight = HUD_BASE_HEIGHT;
        client.gui.rightHeight = HUD_BASE_HEIGHT;
    }

    @Override public boolean hudEvent() {
        boolean cancelled = NeoForge.EVENT_BUS.post(new RenderGuiEvent.Pre(graphics, values.delta)).isCanceled();
        target.resumeUi();
        return !cancelled;
    }

    @Override public void pushLayers() { graphics.pose().pushPose(); }

    @Override public boolean layerEvent(int index) {
        var layer = values.layer;
        var event = new RenderGuiLayerEvent.Pre(graphics, values.delta, layer.name(), layer.layer());
        postLayer(event);
        return !event.isCanceled();
    }

    @Override public void layer(int index) {
        values.layer.layer().render(graphics, values.delta);
        target.resumeUi();
    }

    @Override public void afterLayer(int index) {
        var layer = values.layer;
        postLayer(new RenderGuiLayerEvent.Post(graphics, values.delta, layer.name(), layer.layer()));
    }

    private void postLayer(RenderGuiLayerEvent event) {
        // HUD pre, layer draws and actual listeners each restore the target. Between
        // them the stock layer list and pose stack don't issue graphics commands.
        if (values.layers.getClass() == ArrayList.class && client.getMainRenderTarget().getClass() == MainTarget.class
                && StageDelivery.postEmptyLayer(event)) return;
        NeoForge.EVENT_BUS.post(event);
        target.resumeUi();
    }

    @Override public void advanceLayer() { graphics.pose().translate(0, 0, GuiLayerManager.Z_SEPARATION); }
    @Override public void popLayers() { graphics.pose().popPose(); }

    @Override public void afterHud() {
        NeoForge.EVENT_BUS.post(new RenderGuiEvent.Post(graphics, values.delta));
        target.resumeUi();
    }

    @Override public void endHud() {
        RenderSystem.disableDepthTest();
        clearDepth();
        profiler.pop();
    }

    private static float surfaceTime(Scene scene) {
        return FrameGuard.surfaceDelta() ? scene.delta() : scene.uiPartial();
    }

    @Override public void overlay(Scene scene) {
        try {
            values.overlay.render(graphics, scene.mouseX(), scene.mouseY(), surfaceTime(scene));
        } catch (Throwable cause) {
            throw failed("Rendering overlay", values.overlay.getClass(), scene, cause);
        }
        target.resumeUi();
    }

    @Override public void screen(Scene scene) {
        try {
            ClientHooks.drawScreen(values.screen, graphics, scene.mouseX(), scene.mouseY(), surfaceTime(scene));
        } catch (Throwable cause) {
            throw failed("Rendering screen", values.screen.getClass(), scene, cause);
        }
        target.resumeUi();
    }

    @Override public void narration() {
        try {
            values.screen.handleDelayedNarration();
        } catch (Throwable cause) {
            throw failed("Narrating screen", values.screen.getClass(), null, cause);
        }
    }

    private ReportedException failed(String action, Class<?> type, Scene scene, Throwable cause) {
        var report = CrashReport.forThrowable(cause, action);
        var details = report.addCategory("Client frame");
        details.setDetail("Surface", type.getName());
        if (scene != null) {
            details.setDetail("Mouse location", scene.mouseX() + ", " + scene.mouseY());
            details.setDetail("Screen size", scene.width() + " x " + scene.height()
                    + " @ " + client.getWindow().getGuiScale());
        }
        return new ReportedException(report);
    }

    @Override public void saving() { client.gui.renderSavingIndicator(graphics, values.delta); }

    @Override public void toasts() {
        profiler.push("toasts");
        try {
            client.getToasts().render(graphics);
        } finally {
            profiler.pop();
        }
    }

    @Override public void endUi() {
        try {
            graphics.flush();
        } finally {
            finishPose();
        }
    }

    private void finishPose() {
        if (lightEnabled) {
            lightEnabled = false;
            values.renderer.lightTexture().turnOffLightLayer();
        }
        if (modelPushed) {
            modelPushed = false;
            RenderSystem.getModelViewStack().popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private void endRender() {
        if (renderProfile) {
            renderProfile = false;
            profiler.pop();
        }
    }

    @Override public void post() {
        endRender();
        ClientHooks.fireRenderFramePost(values.delta);
        target.verify();
    }

    @Override public void pie() {
        endRender();
        profiler.push("fpsPie");
        try {
            var pie = new GuiGraphics(client, buffers);
            values.timing.host$pie(pie, values.profile);
            pie.flush();
        } finally {
            profiler.pop();
        }
    }

    @Override public void blit(Present screen, Quad quad) {
        endRender();
        profiler.push("blit");
        client.getMainRenderTarget().unbindWrite();
        RenderSystem.colorMask(true, true, true, false);
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.viewport(0, 0, screen.width(), screen.height());
        RenderSystem.disableBlend();
        try {
            drawScreen(quad);
        } finally {
            RenderSystem.depthMask(true);
            RenderSystem.colorMask(true, true, true, true);
        }
    }

    private void drawScreen(Quad quad) {
        var shader = values.renderer.blitShader;
        shader.setSampler("DiffuseSampler", client.getMainRenderTarget().getColorTextureId());
        shader.apply();
        try {
            // The quad changes the VAO. Make the next immediate draw bind its own buffer again.
            BufferUploader.invalidate();
            quad.draw();
        } finally {
            shader.clear();
        }
    }

    @Override public void finishQuery() {
        TimerQuery.getInstance().ifPresent(query -> values.timing.host$gpuTime(query.endProfile()));
    }

    @Override public FrameWindow window() {
        profiler.popPush("updateDisplay");
        return window;
    }

    @Override public void release() {
        finishPose();
        if (graphics instanceof GuiAccess access) access.host$layout(null);
        graphics = null;
        profiler = null;
        levelProfile = false;
        renderProfile = false;
    }
}

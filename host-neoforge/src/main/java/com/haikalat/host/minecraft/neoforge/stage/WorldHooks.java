package com.haikalat.host.minecraft.neoforge.stage;

import com.haikalat.host.asm.bridge.GlDispatch;
import com.haikalat.host.minecraft.access.HostLevel;
import com.haikalat.host.minecraft.neoforge.model.ExtraGeometry;
import com.haikalat.host.minecraft.blaze3d.NativeTargets;
import com.haikalat.host.minecraft.blaze3d.SharedBuffers;
import com.haikalat.host.minecraft.blaze3d.ViewState;
import com.haikalat.host.renderer.api.event.StageHooks;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.SkyState;
import com.haikalat.host.renderer.api.interop.ExternalDraw;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.culling.Frustum;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Vector3f;

public final class WorldHooks implements StageHooks {
    private final ClientLevel level;
    private final LevelRenderer renderer;
    private final NativeTargets targets;
    private final SharedBuffers shared;
    private final ViewState state;
    private final boolean custom;
    private final StageDelivery delivery = StageDelivery.open();
    private final GlDispatch.Activation setup = this::activateLayer;
    private Camera camera;
    private LightTexture light;
    private PoseStack pose;
    private Frustum frustum;
    private Matrix4f view,projection;
    private FrameInput frame;
    private SkyState sky;
    private Vector3f color;
    private Fog skyRange;

    public WorldHooks(ClientLevel level,LevelRenderer renderer,RenderBuffers buffers,NativeTargets targets,ViewState state) {
        this.level=level;
        this.renderer=renderer;
        this.targets=targets;
        this.state=state;
        shared=new SharedBuffers(buffers);
        var kind=level.effects().getClass();
        custom=kind!=DimensionSpecialEffects.OverworldEffects.class && kind!=DimensionSpecialEffects.NetherEffects.class
                && kind!=DimensionSpecialEffects.EndEffects.class;
    }

    public void prepare(Camera camera,LightTexture light,PoseStack pose,Frustum frustum,Matrix4f view,Matrix4f projection,
                        FrameInput frame,SkyState sky) {
        this.camera=camera;
        this.light=light;
        this.pose=pose;
        this.frustum=frustum;
        this.view=view;
        this.projection=projection;
        this.frame=frame;
        this.sky=sky;
    }

    public ExtraGeometry.AirDispatch airDispatch() {
        return delivery != null && delivery.handlesAir() ? delivery::finishAir : null;
    }

    public static RenderLevelStageEvent.Stage stage(Stage s) {
        return switch (s) {
            case SKY -> RenderLevelStageEvent.Stage.AFTER_SKY;
            case SOLID -> RenderLevelStageEvent.Stage.AFTER_SOLID_BLOCKS;
            case CUTOUT_MIPPED -> RenderLevelStageEvent.Stage.AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS;
            case CUTOUT -> RenderLevelStageEvent.Stage.AFTER_CUTOUT_BLOCKS;
            case ENTITIES -> RenderLevelStageEvent.Stage.AFTER_ENTITIES;
            case BLOCK_ENTITIES -> RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES;
            case TRANSLUCENT -> RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS;
            case TRIPWIRE -> RenderLevelStageEvent.Stage.AFTER_TRIPWIRE_BLOCKS;
            case PARTICLES -> RenderLevelStageEvent.Stage.AFTER_PARTICLES;
            case WEATHER -> RenderLevelStageEvent.Stage.AFTER_WEATHER;
        };
    }

    public static Slot slot(Stage stage,boolean separate) {
        if (!separate) return Slot.MAIN;
        return switch (stage) {
            case TRANSLUCENT -> Slot.TRANSLUCENT;
            case TRIPWIRE,WEATHER -> Slot.WEATHER;
            case PARTICLES -> Slot.PARTICLES;
            default -> Slot.MAIN;
        };
    }

    @Override public void event(Stage stage,ExternalDraw access) {
        boolean separate=targets.separateTransparency();
        Slot slot=slot(stage,separate);
        boolean layered=switch(stage) {
            case SOLID,CUTOUT_MIPPED,CUTOUT,TRANSLUCENT,TRIPWIRE -> true;
            default -> false;
        };
        boolean changeTarget=layered && slot!=Slot.MAIN;
        var snapshot=delivery==null?null:delivery.prepare();
        try (var scope=GlDispatch.event(stage,separate,targets.require(slot),access,snapshot!=null)) {
            try {
                if (layered && !scope.defer(setup)) activateLayer(stage,separate);
                var point=stage(stage);
                var stack=layered || stage==Stage.SKY ? null : pose;
                if (snapshot==null) {
                    ClientHooks.dispatchRenderStage(point,renderer,stack,view,projection,frame.ticks(),camera,frustum);
                } else {
                    var game=Minecraft.getInstance();
                    var profiler=game.getProfiler();
                    profiler.push(point.toString());
                    try {
                        delivery.post(new RenderLevelStageEvent(point,renderer,stack,view,projection,frame.ticks(),
                                game.getTimer(),camera,frustum),snapshot);
                    } finally { profiler.pop(); }
                }
                scope.finish();
                if (scope.physical()) targets.verify(slot);
            } finally {
                if (layered) {
                    // Even a silent layer leaves the selected shader, atlas and depth state behind.
                    if (!scope.physical()) layerState(stage,false);
                    RenderSystem.setShaderTexture(2,0);
                    if (stage==Stage.TRANSLUCENT || stage==Stage.TRIPWIRE) RenderSystem.disableBlend();
                }
                if (changeTarget && scope.physical()) targets.bind(Slot.MAIN);
            }
        }
    }

    private void activateLayer(Stage stage, boolean separate) {
        Slot target = slot(stage,separate);
        if (target != Slot.MAIN) targets.bind(target);
        layerState(stage,true);
    }

    private void layerState(Stage stage, boolean observed) {
        RenderSystem.setShaderTexture(0,targets.texture(frame.blockAtlas()));
        if (observed) RenderSystem.setShaderTexture(2,targets.texture(frame.lightmap()));
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL);
        RenderSystem.setShader(switch (stage) {
            case SOLID -> GameRenderer::getRendertypeSolidShader;
            case CUTOUT_MIPPED -> GameRenderer::getRendertypeCutoutMippedShader;
            case CUTOUT -> GameRenderer::getRendertypeCutoutShader;
            case TRIPWIRE -> GameRenderer::getRendertypeTripwireShader;
            default -> GameRenderer::getRendertypeTranslucentShader;
        });
        if (stage==Stage.TRANSLUCENT || stage==Stage.TRIPWIRE) {
            if (observed) RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
        }
    }

    @Override public boolean customDimension() { return custom; }
    @Override public boolean dimension(Dimension effect) {
        var effects=level.effects();
        return switch(effect) {
            case SKY -> effects.renderSky(level,frame.ticks(),frame.tick(),view,camera,projection,sky.foggy(),()->applyFog(skyRange,true));
            case CLOUDS -> effects.renderClouds(level,frame.ticks(),frame.tick(),pose,frame.x(),frame.y(),frame.z(),view,projection);
            case WEATHER -> effects.renderSnowAndRain(level,frame.ticks(),frame.tick(),light,frame.x(),frame.y(),frame.z());
        };
    }

    @Override public Fog fog(Fog fog,boolean isSky) {
        if (isSky) {
            color=ClientHooks.getFogColor(camera,frame.tick(),level,frame.radius(),sky.darken(),fog.red(),fog.green(),fog.blue());
            RenderSystem.clearColor(color.x,color.y,color.z,0);
            RenderSystem.setShaderFogColor(color.x,color.y,color.z);
            skyRange=fog;
        }
        return applyFog(fog,isSky);
    }

    private Fog applyFog(Fog fog,boolean isSky) {
        var shape=fog.cylindrical()?FogShape.CYLINDER:FogShape.SPHERE;
        RenderSystem.setShaderFogStart(fog.start());
        RenderSystem.setShaderFogEnd(fog.end());
        RenderSystem.setShaderFogShape(shape);
        ClientHooks.onFogRender(isSky?FogRenderer.FogMode.FOG_SKY:FogRenderer.FogMode.FOG_TERRAIN,
                camera.getFluidInCamera(),camera,frame.tick(),isSky?frame.distance():Math.max(frame.distance(),32),
                fog.start(),fog.end(),shape);
        return new Fog(color.x,color.y,color.z,RenderSystem.getShaderFogStart(),RenderSystem.getShaderFogEnd(),
                RenderSystem.getShaderFogShape()==FogShape.CYLINDER);
    }

    @Override public boolean emptyBatch(Batch batch) {
        return pose.clear() && shared.empty(batch);
    }
    @Override public void finishBatch(Batch batch) {
        if (!pose.clear()) throw new IllegalStateException("Unbalanced shared pose stack at "+batch);
        shared.finish(batch);
    }
    @Override public boolean darkLighting() { return level.effects().constantAmbientLight(); }
    @Override public void prepareEntities() { state.entities(view,darkLighting()); }
    @Override public void prepareWeather(boolean separate) { state.weather(separate,true); }
    @Override public void finishWeather(boolean separate) { state.weather(separate,false); }
    @Override public void particleTarget(boolean enable) { targets.bind(enable?Slot.PARTICLES:Slot.MAIN); }
    @Override public boolean consumeOutlineRequest() { return ((HostLevel)renderer).host$consumeOutline(); }
    @Override public void endView() { state.finish(); }

    public void release() {
        camera = null;
        light = null;
        pose = null;
        frustum = null;
        view = projection = null;
        frame = null;
        sky = null;
        color = null;
        skyRange = null;
    }
}

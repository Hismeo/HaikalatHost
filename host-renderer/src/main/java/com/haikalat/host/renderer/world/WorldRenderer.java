package com.haikalat.host.renderer.world;

import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.event.StageHooks;
import com.haikalat.host.renderer.api.event.StageHooks.Batch;
import com.haikalat.host.renderer.api.event.StageHooks.Dimension;
import com.haikalat.host.renderer.api.event.StageHooks.Stage;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.ParticleBatch;
import com.haikalat.host.renderer.api.input.SkyState;
import com.haikalat.host.renderer.api.input.WorldInput;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.blockentity.BlockEntities;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.entity.Entities;
import com.haikalat.host.renderer.external.ExternalGateway;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.model.WorldText;
import com.haikalat.host.renderer.overlay.Overlays;
import com.haikalat.host.renderer.particle.Particles;
import com.haikalat.host.renderer.runtime.FrameCoordinator;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.sky.SkyRenderer;
import com.haikalat.host.renderer.sky.cloud.CloudRenderer;
import com.haikalat.host.renderer.sky.fog.FogModel;
import com.haikalat.host.renderer.terrain.TerrainWorld;
import com.haikalat.host.renderer.weather.WeatherRenderer;
import com.haikalat.host.renderer.weather.border.BorderRenderer;

/** The only world scheduler. Synchronous callbacks are interleaved with graph intervals, never replayed. */
public final class WorldRenderer implements WorldLayout.View, AutoCloseable {
    private final WorldGraph graph;
    private final ExternalGateway gateway;
    private final TerrainWorld terrain;
    private final Frustum frustum=new Frustum();
    private final FogModel fogModel=new FogModel();
    private final SkyRenderer sky=new SkyRenderer();
    private final CloudRenderer clouds=new CloudRenderer();
    private final WeatherRenderer weather=new WeatherRenderer();
    private final BorderRenderer border=new BorderRenderer();
    private final ModelDraw models;
    private final Entities entities;
    private final BlockEntities blocks;
    private final Particles particles;
    private final Overlays overlays;
    private WorldInput input;
    private StageHooks hooks;
    private FrameInput frame;
    private SkyState atmosphere;
    private Fog skyFog, fog;
    private boolean separate, outline;
    private final boolean deferred;
    private final Counters counters;

    public WorldRenderer(FrameCoordinator frames,Counters counters,RenderOptions options) {
        this.deferred=options.deferredWorld();
        this.counters=counters;
        graph=new WorldGraph(frames,counters,options);
        gateway=new ExternalGateway(frames,graph,counters);
        terrain=new TerrainWorld(counters,options.terrain());
        models=new ModelDraw(graph);
        var text=new WorldText(graph);
        entities=new Entities(frustum,terrain,graph,gateway,counters,models,text);
        blocks=new BlockEntities(models,text,frustum,gateway);
        particles=new Particles(graph,frustum,gateway);
        overlays=new Overlays(graph,text);
    }

    public TerrainWorld terrain() { return terrain; }

    public void render(WorldInput data) {
        input=data;
        hooks=data.hooks();
        try {
            frame=input.frame();
            graph.begin(frame,input.targets());
            WorldLayout.render(this);
            graph.submit();
            terrain.submitted();
        } finally {
            models.discardSheets();
            try {
                try { graph.end(); }
                finally { hooks.endView(); }
            }
            finally {
                input=null;
                hooks=null;
                frame=null;
                atmosphere=null;
            }
        }
    }

    @Override public boolean separate() {
        separate=input.targets().separateTransparency();
        return separate;
    }

    @Override public void issue(WorldPass pass) {
        graph.stage(pass.name());
        switch (pass) {
            case PREPARE -> {
                atmosphere=input.sky();
                fogModel.sample(frame,atmosphere);
                skyFog=hooks.fog(fogModel.range(atmosphere,true,frame.distance()),true);
                graph.clear(Slot.MAIN,skyFog.red(),skyFog.green(),skyFog.blue(),0);
            }
            case SKY -> {
                if (!dimension(Dimension.SKY)) sky.render(graph,atmosphere,skyFog);
                event(Stage.SKY);
                // Terrain fog and section capture may invoke independent, untracked extensions.
                // No recorded sky command may cross that boundary, even with silent stage listeners.
                if (graph.pending()) graph.submit();
                fog=hooks.fog(fogModel.range(atmosphere,false,frame.distance()),false);
            }
            case VISIBILITY -> {
                frustum.update(frame);
                terrain.update(frame,input.sections(),frustum);
            }
            case BUILD -> terrain.build(frame,input.sections());
            case SOLID -> layer(Layer.SOLID,Slot.MAIN,Stage.SOLID);
            case MIPPED -> layer(Layer.CUTOUT_MIPPED,Slot.MAIN,Stage.CUTOUT_MIPPED);
            case CUTOUT -> layer(Layer.CUTOUT,Slot.MAIN,Stage.CUTOUT);
            case ENTITIES -> {
                hooks.prepareEntities();
                models.frame(fog,hooks.darkLighting());
                models.time(frame.time());
                if (input.targets().separateTransparency()) {
                    clearDepthCopy(Slot.ITEMS);
                    graph.clear(Slot.WEATHER,0,0,0,0);
                }
                if (input.targets().outlines()) graph.clear(Slot.OUTLINE,0,0,0,0);
                outline=entities.render(frame,input.entities());
                finish(Batch.ENTITIES);
                event(Stage.ENTITIES);
            }
            case BLOCK_ENTITIES -> {
                outline |= blocks.render(frame,terrain,input.blockEntities());
                finish(Batch.BLOCK_ENTITIES);
                outline |= hooks.consumeOutlineRequest();
                if (outline && input.targets().outlines()) graph.composite(true);
                event(Stage.BLOCK_ENTITIES);
            }
            case DAMAGE -> {
                overlays.begin(frame,fog);
                input.overlays().damage(overlays);
            }
            case OVERLAYS -> {
                var source=input.overlays();
                if (source.hasHighlight()) {
                    graph.submit();
                    source.highlight(overlays);
                    gateway.returned();
                }
                overlays.debug(source);
                if (models.hasSheets()) {
                    if (!hooks.emptyBatch(Batch.TAIL)) finish(Batch.TAIL);
                    models.flushSheets();
                }
                finish(Batch.OVERLAYS);
            }
            case SOLID_PARTICLES -> particles.draw(frame,fog,input.particles(),ParticleBatch.Pass.OPAQUE);
            case TRANSLUCENT -> {
                if (separate) clearDepthCopy(Slot.TRANSLUCENT);
                layer(Layer.TRANSLUCENT,separate?Slot.TRANSLUCENT:Slot.MAIN,Stage.TRANSLUCENT);
            }
            case FLUSH -> finish(Batch.TRANSLUCENT);
            case TRIPWIRE -> layer(Layer.TRIPWIRE,separate?Slot.WEATHER:Slot.MAIN,Stage.TRIPWIRE);
            case PARTICLES -> {
                if (separate) {
                    clearDepthCopy(Slot.PARTICLES);
                    hooks.particleTarget(true);
                }
                try {
                    particles.draw(frame,fog,input.particles(),separate?ParticleBatch.Pass.ALL:ParticleBatch.Pass.TRANSPARENT);
                    event(Stage.PARTICLES);
                } finally {
                    if (separate) hooks.particleTarget(false);
                }
            }
            case CLOUDS -> {
                if (separate) graph.clear(Slot.CLOUDS,0,0,0,0);
                if (atmosphere.cloudQuality()!=SkyState.CloudQuality.OFF && !dimension(Dimension.CLOUDS))
                    clouds.render(graph,frame,atmosphere,fog,separate);
            }
            case WEATHER -> {
                hooks.prepareWeather(separate);
                try {
                    if (!dimension(Dimension.WEATHER))
                        weather.render(graph,frame,input.weather(),atmosphere.rain(),fog,separate);
                    event(Stage.WEATHER);
                    border.render(graph,frame,input.weather().border(),separate);
                } finally {
                    hooks.finishWeather(separate);
                }
                if (separate) graph.composite(false);
            }
            case DEBUG -> {
                overlays.sections(terrain,input.overlays());
                finish(Batch.TAIL);
            }
        }
    }

    private void clearDepthCopy(Slot target) {
        graph.clear(target,0,0,0,0);
        graph.copyDepth(target);
    }

    private void layer(Layer layer,Slot target,Stage callback) {
        terrain.draw(graph,target,layer,frame,fog);
        event(callback);
    }

    private void event(Stage stage) {
        gateway.event(hooks,stage);
        frame=input.frame();
        graph.refresh(frame);
    }

    private boolean dimension(Dimension effect) {
        if (!hooks.customDimension()) return false;
        graph.submit();
        boolean claimed=hooks.dimension(effect);
        gateway.returned();
        frame=input.frame();
        graph.refresh(frame);
        return claimed;
    }

    private void finish(Batch batch) {
        if (hooks.emptyBatch(batch)) {
            counters.emptyBatches++;
            if (graph.pending()) {
                if (deferred) counters.retainedBatches++;
                else graph.submit();
            }
            return;
        }
        if (graph.pending()) graph.submit();
        counters.nativeBatches++;
        hooks.finishBatch(batch);
        gateway.returned();
    }

    @Override public void close() {
        try { terrain.close(); }
        finally {
            sky.close();
            clouds.close();
            graph.close();
        }
    }
}

package com.haikalat.host.renderer.world;

import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.event.StageHooks;
import com.haikalat.host.renderer.api.event.StageHooks.Batch;
import com.haikalat.host.renderer.api.event.StageHooks.Dimension;
import com.haikalat.host.renderer.api.event.StageHooks.Stage;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.frame.CpuFrames;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.ParticleBatch;
import com.haikalat.host.renderer.api.input.SkyState;
import com.haikalat.host.renderer.api.input.WorldInput;
import com.haikalat.host.renderer.api.input.WorldSources;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.api.interop.Targets;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.external.ExternalGateway;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.runtime.FrameCoordinator;
import com.haikalat.host.renderer.sky.SkyRenderer;
import com.haikalat.host.renderer.sky.cloud.CloudRenderer;
import com.haikalat.host.renderer.sky.fog.FogModel;
import com.haikalat.host.renderer.terrain.TerrainWorld;

/** The only world scheduler. Synchronous callbacks are interleaved with graph intervals, never replayed. */
public final class WorldRenderer implements WorldLayout.View, AutoCloseable {
    private final WorldGraph graph;
    private final ExternalGateway gateway;
    private final TerrainWorld terrain;
    private final FogModel fogModel=new FogModel();
    private final SkyRenderer sky=new SkyRenderer();
    private final CloudRenderer clouds=new CloudRenderer();
    private final WorldCollector collect;
    private Targets targets;
    private StageHooks hooks;
    private FrameInput frame;
    private SkyState atmosphere;
    private Fog skyFog, fog;
    private boolean separate, outline, reordered;
    private final boolean deferred;
    private final Counters counters;

    public WorldRenderer(FrameCoordinator frames,Counters counters,RenderOptions options) {
        this.deferred=options.deferredWorld();
        this.counters=counters;
        graph=new WorldGraph(frames,counters,options);
        gateway=new ExternalGateway(frames,graph,counters);
        terrain=new TerrainWorld(counters,options.terrain());
        collect = new WorldCollector(graph.geometry(), terrain, gateway, counters);
    }

    public TerrainWorld terrain() { return terrain; }

    public void render(WorldInput data, WorldSources sources, Targets targets, StageHooks hooks) {
        this.targets = targets;
        this.hooks = hooks;
        collect.begin(sources);
        try {
            frame=data.frame();
            atmosphere=data.sky();
            graph.begin(frame, targets, CpuFrames.index(data.ticket()));
            WorldLayout.render(this);
            graph.submit();
            terrain.submitted();
        } finally {
            collect.end();
            try {
                try { graph.end(); }
                finally { hooks.endView(); }
            }
            finally {
                this.targets = null;
                this.hooks = null;
                frame=null;
                atmosphere=null;
            }
        }
    }

    @Override public boolean separate() {
        separate=targets.separateTransparency();
        return separate;
    }

    @Override public void issue(WorldPass pass) {
        graph.stage(pass.name());
        switch (pass) {
            case PREPARE -> {
                collect.prepare(frame);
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
                // Apply any changes from the sky and fog hooks before accepting worker results.
                collect.refreshColumns(frame);
                terrain.beginUpload(frame);
                reordered = collect.select(frame);
            }
            case BUILD -> {
                reordered = collect.sections(frame, reordered);
                terrain.finishUpload(frame, reordered);
            }
            case SOLID -> layer(Layer.SOLID,Slot.MAIN,Stage.SOLID);
            case MIPPED -> layer(Layer.CUTOUT_MIPPED,Slot.MAIN,Stage.CUTOUT_MIPPED);
            case CUTOUT -> layer(Layer.CUTOUT,Slot.MAIN,Stage.CUTOUT);
            case ENTITIES -> {
                hooks.prepareEntities();
                if (targets.separateTransparency()) {
                    clearDepthCopy(Slot.ITEMS);
                    graph.clear(Slot.WEATHER,0,0,0,0);
                }
                if (targets.outlines()) graph.clear(Slot.OUTLINE,0,0,0,0);
                graph.beginShared();
                outline = collect.entities(frame, fog, hooks.darkLighting());
                graph.endShared();
                finish(Batch.ENTITIES);
                event(Stage.ENTITIES);
            }
            case BLOCK_ENTITIES -> {
                outline |= collect.blocks(frame);
                finish(Batch.BLOCK_ENTITIES);
                outline |= hooks.consumeOutlineRequest();
                if (outline && targets.outlines()) graph.composite(true);
                event(Stage.BLOCK_ENTITIES);
            }
            case DAMAGE -> collect.damage(frame, fog, graph.target(Slot.MAIN).height());
            case OVERLAYS -> {
                if (collect.hasHighlight()) {
                    graph.submit();
                    try { collect.highlight(); }
                    finally { gateway.returned(); }
                }
                collect.debug();
                if (collect.hasSheets()) {
                    if (!hooks.emptyBatch(Batch.TAIL)) finish(Batch.TAIL);
                    collect.sheets();
                }
                finish(Batch.OVERLAYS);
            }
            case SOLID_PARTICLES -> collect.particles(frame, fog, ParticleBatch.Pass.OPAQUE);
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
                    collect.particles(frame, fog, separate?ParticleBatch.Pass.ALL:ParticleBatch.Pass.TRANSPARENT);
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
                        collect.precipitation(frame, fog, atmosphere.rain(), separate);
                    event(Stage.WEATHER);
                    collect.border(frame, separate);
                } finally {
                    hooks.finishWeather(separate);
                }
                if (separate) graph.composite(false);
            }
            case DEBUG -> {
                collect.sectionDebug();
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
        graph.consume();
        gateway.event(hooks,stage);
        refreshView();
    }

    private boolean dimension(Dimension effect) {
        if (!hooks.customDimension()) return false;
        graph.submit();
        boolean claimed=hooks.dimension(effect);
        gateway.returned();
        refreshView();
        return claimed;
    }

    private void refreshView() {
        var next = collect.refresh(frame);
        if (next == frame) return;
        graph.refresh(next);
        frame = next;
    }

    private void finish(Batch batch) {
        graph.consume();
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

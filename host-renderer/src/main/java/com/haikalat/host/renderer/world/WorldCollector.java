package com.haikalat.host.renderer.world;

import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.ParticleBatch;
import com.haikalat.host.renderer.api.input.WorldSources;
import com.haikalat.host.renderer.blockentity.BlockEntities;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.entity.Entities;
import com.haikalat.host.renderer.external.ExternalBarrier;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.model.WorldText;
import com.haikalat.host.renderer.overlay.Overlays;
import com.haikalat.host.renderer.particle.Particles;
import com.haikalat.host.renderer.resource.mesh.GeometryBuffer;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.TerrainWorld;
import com.haikalat.host.renderer.weather.WeatherRenderer;
import com.haikalat.host.renderer.weather.border.BorderRenderer;

/** Live sampling stops here. Only value ranges and explicit native barriers cross into playback. */
final class WorldCollector {
    private final GeometryBuffer geometry;
    private final TerrainWorld terrain;
    private final Frustum frustum = new Frustum();
    private final WeatherRenderer weather = new WeatherRenderer();
    private final BorderRenderer border = new BorderRenderer();
    private final ModelDraw models;
    private final Entities entities;
    private final BlockEntities blocks;
    private final Particles particles;
    private final Overlays overlays;
    private WorldSources sources;

    WorldCollector(GeometryBuffer geometry, TerrainWorld terrain, ExternalBarrier barrier, Counters counters) {
        this.geometry = geometry;
        this.terrain = terrain;
        models = new ModelDraw(geometry);
        var text = new WorldText(geometry);
        entities = new Entities(frustum, terrain, geometry, barrier, counters, models, text);
        blocks = new BlockEntities(models, text, frustum, barrier);
        particles = new Particles(geometry, frustum, barrier);
        overlays = new Overlays(geometry, text);
    }

    void begin(WorldSources sources) { this.sources = sources; }
    FrameInput refresh(FrameInput frame) {
        var next = sources.refresh(frame);
        if (next != frame) frustum.update(next);
        return next;
    }

    void prepare(FrameInput frame) { terrain.collector().prepare(frame, sources.sections(), frustum); }
    void refreshColumns(FrameInput frame) { terrain.collector().refreshColumns(frame, sources.sections()); }
    boolean select(FrameInput frame) { return terrain.collector().select(frame, frustum); }
    boolean sections(FrameInput frame, boolean reordered) {
        return terrain.collector().capture(frame, sources.sections(), reordered, frustum);
    }

    boolean entities(FrameInput frame, Fog fog, boolean dark) {
        models.frame(fog, dark);
        models.time(frame.time());
        return entities.collect(frame, sources.entities());
    }

    boolean blocks(FrameInput frame) { return blocks.collect(frame, terrain, sources.blockEntities()); }

    void damage(FrameInput frame, Fog fog, int height) {
        overlays.begin(frame, fog, height);
        sources.overlays().damage(overlays);
    }

    boolean hasHighlight() { return sources.overlays().hasHighlight(); }
    void highlight() { sources.overlays().highlight(overlays); }
    void debug() { overlays.debug(sources.overlays()); }
    boolean hasSheets() { return models.hasSheets(); }
    void sheets() { models.flushSheets(); }

    void particles(FrameInput frame, Fog fog, ParticleBatch.Pass pass) {
        particles.collect(frame, fog, sources.particles(), pass);
    }

    void precipitation(FrameInput frame, Fog fog, float rain, boolean separate) {
        weather.collect(geometry, frame, sources.weather(), rain, fog, separate);
    }

    void border(FrameInput frame, boolean separate) {
        border.collect(geometry, frame, sources.weather().border(), separate);
    }

    void sectionDebug() { overlays.sections(terrain.collector(), sources.overlays()); }

    void end() {
        sources = null;
        models.discardSheets();
    }
}

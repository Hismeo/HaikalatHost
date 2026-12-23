package com.haikalat.host.renderer.api.event;

import com.haikalat.host.renderer.api.interop.ExternalDraw;

/** The adapter translates these points to events, buffer boundaries and dimension extensions. */
public interface StageHooks {
    enum Stage {
        SKY, SOLID, CUTOUT_MIPPED, CUTOUT, ENTITIES, BLOCK_ENTITIES, TRANSLUCENT, TRIPWIRE, PARTICLES, WEATHER
    }
    enum Dimension { SKY, CLOUDS, WEATHER }
    //TODO 你的枚举定义来源是什么 很奇怪
    enum Batch { ENTITIES, BLOCK_ENTITIES, OVERLAYS, TRANSLUCENT, TAIL }

    void event(Stage stage, ExternalDraw access);
    boolean customDimension();
    boolean dimension(Dimension effect);
    /** Only true when ending the adapter's batch here is proven to have no effect. */
    default boolean emptyBatch(Batch batch) { return false; }
    void finishBatch(Batch batch);
    Fog fog(Fog fog, boolean sky);
    boolean darkLighting();
    void prepareEntities();
    void prepareWeather(boolean separate);
    void finishWeather(boolean separate);
    void particleTarget(boolean enable);
    boolean consumeOutlineRequest();
    void endView();
}

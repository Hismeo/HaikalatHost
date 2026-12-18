package com.haikalat.host.renderer.api.input;

import com.haikalat.host.renderer.api.event.StageHooks;
import com.haikalat.host.renderer.api.interop.Targets;

/** Providers are read at the stage that consumes them, including after foreign callbacks. */
public interface WorldInput {
    FrameInput frame();
    Targets targets();
    StageHooks hooks();
    SkyState sky();
    WeatherInput weather();
    SectionInput sections();
    EntityBatch entities();
    BlockEntityBatch blockEntities();
    ParticleBatch particles();
    OverlayInput overlays();
}

package com.haikalat.host.renderer.api.input;

/** Owner-thread sampling and synchronous interop only. Never retained by a submitted pass. */
public interface WorldSources {
    /** Return the same immutable view if a callback left the camera unchanged. */
    FrameInput refresh(FrameInput frame);
    WeatherInput weather();
    SectionInput sections();
    EntityBatch entities();
    BlockEntityBatch blockEntities();
    ParticleBatch particles();
    OverlayInput overlays();
}

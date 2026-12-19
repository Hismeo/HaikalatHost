package com.haikalat.host.renderer.api.input;

/** Published CPU values. The native callback bindings are kept separately on the owner thread. */
public record WorldInput(long ticket, long generation, FrameInput frame, SkyState sky) {}

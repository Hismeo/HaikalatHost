package com.haikalat.host.renderer.external;

/** Immediate native draw only. Complete all preceding Host work before entering foreign code. */
public interface ExternalBarrier {
    void beforeObject();
    void returned();
}

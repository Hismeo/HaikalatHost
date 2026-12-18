package com.haikalat.host.renderer.api.interop;

/** Valid only for the synchronous callback that received it. */
public interface ExternalDraw {
    void beforeRealGl();
    boolean recordArrays(int mode, int first, int count);
    void finish();
}

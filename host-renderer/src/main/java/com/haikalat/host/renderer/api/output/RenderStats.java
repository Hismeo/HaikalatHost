package com.haikalat.host.renderer.api.output;

public record RenderStats(int sections, int rendered, int builds, int pending, long retired,
                          int renderedEntities, int culledEntities, long submissions, long callbacks,
                          long handoffs, long compatibilityDraws, long discardedBuilds) {
    public static final RenderStats EMPTY = new RenderStats(0,0,0,0,0,0,0,0,0,0,0,0);
}

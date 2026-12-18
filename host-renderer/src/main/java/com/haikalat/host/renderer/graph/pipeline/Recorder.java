package com.haikalat.host.renderer.graph.pipeline;

import com.kaleblangley.haikalat.core.command.CommandBuffer;

@FunctionalInterface
public interface Recorder {
    int GEOMETRY = 1;
    int BLEND_PARAMETERS = 2;
    int INDIRECT_BUFFER = 4;
    int ALL = GEOMETRY | BLEND_PARAMETERS | INDIRECT_BUFFER;

    void record(CommandBuffer commands);

    /** Only opt out of saving state when the entire recorder has known effects. */
    default int effects() { return ALL; }

    /** An indirect table has an optional compute producer. Its status is final at submit time,
     * after the current clip and culling state are known. */
    interface Indirect extends Recorder {
        boolean needsUpdate();
        void update(CommandBuffer commands);
    }
}

package com.haikalat.host.renderer.terrain;

/**
 * Contiguous runs only. The command and offset streams stay in section order across
 * blocks. BaseInstance is the original draw number, including in a replayed suffix.
 */
final class BlockRuns {
    private final int[] blocks, ends;
    private int size;

    BlockRuns(int capacity) {
        blocks = new int[capacity];
        ends = new int[capacity];
    }

    void reset() { size = 0; }

    void append(int block) {
        if (size == 0 || blocks[size - 1] != block) {
            blocks[size] = block;
            ends[size] = size == 0 ? 0 : ends[size - 1];
            size++;
        }
        ends[size - 1]++;
    }

    int size() { return size; }
    int block(int run) { return blocks[run]; }
    int start(int run) { return run == 0 ? 0 : ends[run - 1]; }
    int end(int run) { return ends[run]; }
    int count(int run) { return end(run) - start(run); }
    long offset(int run) { return (long) start(run) * SolidDrawBatch.COMMAND_BYTES; }
}

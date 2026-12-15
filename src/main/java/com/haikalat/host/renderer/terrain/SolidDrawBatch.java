package com.haikalat.host.renderer.terrain;

import java.nio.ByteBuffer;

/** Ordered section draws. Direct playback keeps only its five fields. MDI uses the GL layouts. */
final class SolidDrawBatch {
    static final int COMMAND_BYTES = 5 * Integer.BYTES;
    // A per-instance vec3 attribute needs no std430 array padding.
    static final int OFFSET_BYTES = 3 * Float.BYTES;

    private final ByteBuffer commands;
    private final ByteBuffer offsets;
    private final int[] indexData;
    private final float[] originData;
    private int size;

    SolidDrawBatch(int capacity, ByteBuffer commands, ByteBuffer offsets, boolean direct) {
        this.commands = commands;
        this.offsets = offsets;
        indexData = direct ? new int[capacity * 2] : null;
        originData = direct ? new float[capacity * 3] : null;
    }

    void reset() {
        size = 0;
        if (indexData == null) {
            commands.clear();
            offsets.clear();
        }
    }

    void append(int indexCount, int baseVertex, int x, int y, int z, double cameraX, double cameraY, double cameraZ) {
        appendIndexed(indexCount, 0, baseVertex, x, y, z, cameraX, cameraY, cameraZ);
    }

    void appendIndexed(int indexCount, int firstIndex, int baseVertex, int x, int y, int z,
                       double cameraX, double cameraY, double cameraZ) {
        float dx = (float) (x - cameraX);
        float dy = (float) (y - cameraY);
        float dz = (float) (z - cameraZ);
        if (indexData != null) {
            if (firstIndex != 0) throw new IllegalStateException("Direct draws require sequential indices");
            int index = size * 2;
            int origin = size * 3;
            indexData[index] = indexCount;
            indexData[index + 1] = baseVertex;
            originData[origin] = dx;
            originData[origin + 1] = dy;
            originData[origin + 2] = dz;
        } else {
            // Each command selects its own instanced attribute. GPU culling only changes instanceCount.
            commands.putInt(indexCount).putInt(1).putInt(firstIndex).putInt(baseVertex).putInt(size);
            offsets.putFloat(dx).putFloat(dy).putFloat(dz);
        }
        size++;
    }

    /** Refresh the per-draw attribute only. The indirect command buffer is still resident on the device. */
    void writeOffsets(int[] origins, int count, double cameraX, double cameraY, double cameraZ) {
        offsets.clear();
        for (int i = 0; i < count * 3; i += 3) {
            offsets.putFloat((float) (origins[i] - cameraX)).putFloat((float) (origins[i + 1] - cameraY))
                    .putFloat((float) (origins[i + 2] - cameraZ));
        }
        size = count;
    }

    int indexCount(int draw) { return indexData[draw * 2]; }
    int baseVertex(int draw) { return indexData[draw * 2 + 1]; }
    float x(int draw) { return indexData != null ? originData[draw * 3] : offsets.getFloat(draw * OFFSET_BYTES); }
    float y(int draw) { return indexData != null ? originData[draw * 3 + 1] : offsets.getFloat(draw * OFFSET_BYTES + Float.BYTES); }
    float z(int draw) { return indexData != null ? originData[draw * 3 + 2] : offsets.getFloat(draw * OFFSET_BYTES + 2 * Float.BYTES); }

    ByteBuffer commandsForUpload() { return commands.flip(); }
    ByteBuffer offsetsForUpload() { return offsets.flip(); }
}

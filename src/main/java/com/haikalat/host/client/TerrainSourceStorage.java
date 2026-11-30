package com.haikalat.host.client;

import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;

import java.nio.ByteBuffer;

/** Render-thread metadata for owned stock section buffers, not a cache of arbitrary GL queries. */
public final class TerrainSourceStorage {
    // Do not leave an arbitrarily large store on a section reused with a much smaller mesh.
    private static final int MAX_SLACK_BYTES = 64 * 1024;
    private static final int MAX_TOTAL_SLACK_BYTES = 32 * 1024 * 1024;
    private static final Int2LongOpenHashMap SOURCES = new Int2LongOpenHashMap();
    private static int retainedSlackBytes;

    private TerrainSourceStorage() {}

    public static boolean tryUpdate(GlBuffer buffer, ByteBuffer data) {
        int bytes = data.remaining();
        int name = buffer.id();
        long previous = SOURCES.get(name);
        int capacity = capacity(previous);
        if (bytes <= 0 || bytes > capacity || capacity - bytes > Math.min(bytes, MAX_SLACK_BYTES)) return false;
        int slack = capacity - bytes;
        if (retainedSlackBytes - slackBytes(previous) + slack > MAX_TOTAL_SLACK_BYTES) return false;

        // Unlike glBufferData, an in-bounds subdata write cannot replace the verified store.
        forget(name);
        buffer.update(0L, data);
        SOURCES.put(name, pack(capacity, bytes));
        retainedSlackBytes += slack;
        return true;
    }

    public static void allocated(int name, int requestedBytes) {
        // GL allocation returns void. Never infer the actual size from its argument.
        forget(name);
        if (requestedBytes > 0) SOURCES.put(name, pack(0, requestedBytes));
    }

    static void verified(int name, int actualBytes) {
        long source = SOURCES.get(name);
        if (source != 0L && capacity(source) == 0) {
            if (actualBytes > 0 && actualBytes == bytes(source)) SOURCES.put(name, pack(actualBytes, actualBytes));
            else SOURCES.remove(name);
        }
    }

    static int knownBytes(int name) {
        long source = SOURCES.get(name);
        return capacity(source) == 0 ? -1 : Math.max(0, bytes(source));
    }

    public static void discardPayload(int name) {
        long source = SOURCES.get(name);
        if (capacity(source) == 0) forget(name);
        // A negative length means the section moved: retain capacity, not permission to copy old data.
        else SOURCES.put(name, pack(capacity(source), -Math.abs(bytes(source))));
    }

    public static void forget(int name) { retainedSlackBytes -= slackBytes(SOURCES.remove(name)); }

    static int retainedSlackBytes() { return retainedSlackBytes; }

    static void clear() {
        SOURCES.clear();
        retainedSlackBytes = 0;
    }

    private static int slackBytes(long value) { return capacity(value) == 0 ? 0 : capacity(value) - Math.abs(bytes(value)); }
    private static long pack(int capacity, int bytes) { return (long) capacity << 32 | Integer.toUnsignedLong(bytes); }
    private static int capacity(long value) { return (int) (value >>> 32); }
    private static int bytes(long value) { return (int) value; }
}

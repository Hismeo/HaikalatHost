package com.haikalat.check.performance;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.Properties;

/** Probe only. Start before warmup so every returned range has an observed allocation. */
public final class RangeCapture {
    private static final IdentityHashMap<Object, Integer> arenas = new IdentityHashMap<>();
    private static final ByteBuffer events = ByteBuffer.allocate(8 << 20).putInt(0x48415231).putInt(0);
    private static int count;
    private static boolean sealed;

    private RangeCapture() {}

    public static synchronized void event(Object arena, int capacity, int offset, int length) {
        if (sealed) return;
        if (events.remaining() < 16) throw new IllegalStateException("Too many terrain allocations");
        int id = arenas.computeIfAbsent(arena, ignored -> arenas.size());
        events.putInt(id).putInt(capacity).putInt(offset).putInt(length);
        count++;
    }

    static synchronized void save(Properties info) throws IOException {
        sealed = true;
        if (count < 1024 || arenas.isEmpty()) throw new IllegalStateException("Insufficient range events");
        events.putInt(4, count);
        try (var stream = new FileOutputStream("ranges.bin")) {
            stream.write(events.array(), 0, events.position());
        }
        info.setProperty("traverse.range_arenas", Integer.toString(arenas.size()));
        info.setProperty("traverse.range_events", Integer.toString(count));
        arenas.clear();
    }
}

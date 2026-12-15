package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;
import com.kaleblangley.haikalat.gpu.memory.BufferArena;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

/** One complete captured allocation/physical-return schedule per op. No GL or synthetic eviction policy. */
public final class RangeReplayPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-range-replay"; }
    @Override public List<String> variants() { return List.of("exact", "align16", "align64", "align128", "align256"); }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        int quantum = variant.equals("exact") ? 1 : Integer.parseInt(variant.substring(5));
        var in = new DataInputStream(input);
        if (in.readInt() != 0x48415231) throw new IOException("Expected HAR1 arena events");
        int count = in.readInt();
        if (count < 1024 || count > 524288) throw new IOException("Invalid event count");
        int[] sizes = new int[count], arenaIds = new int[count], returns = new int[count];
        var reference = new BufferArena[32];
        var allocations = new BufferArena.Allocation[count];
        var slots = new HashMap<Long, Integer>();
        int pools = 0, accepted = 0, released = 0;
        for (int i = 0; i < count; i++) {
            int id = in.readInt(), capacity = in.readInt(), offset = in.readInt(), size = in.readInt();
            if (id < 0 || id > pools || id >= reference.length || capacity <= 0 || capacity > (1 << 27)
                    || offset < -1 || offset >= capacity || size == 0 || size < -capacity || size > capacity) {
                throw new IOException("Invalid range event " + i);
            }
            if (id == pools) reference[pools++] = new BufferArena(capacity);
            var arena = reference[id];
            if (arena.capacity() != capacity) throw new IOException("Unexpected change of capacity");
            long key = ((long) id << 32) | (offset & 0xffffffffL);
            if (size > 0) {
                // Verify even the failed requests at the original capacities before measuring.
                var slot = arena.tryAllocate(size);
                if ((slot == null ? -1 : slot.offset()) != offset) throw new IOException("Different reservation at " + i);
                if (slot == null) continue;
                if (slots.put(key, accepted) != null) throw new IOException("Duplicate live range");
                allocations[accepted] = slot;
            } else {
                Integer index = slots.remove(key);
                if (index == null || sizes[index] != -size) throw new IOException("Unmatched physical return");
                allocations[index].close();
                returns[accepted] = index;
                released++;
            }
            sizes[accepted] = size;
            arenaIds[accepted] = id;
            accepted++;
        }
        if (in.read() != -1 || released == 0) throw new IOException("Invalid arena lifetime capture");
        int[] capacities = new int[pools];
        for (int i = 0; i < pools; i++) {
            // Common headroom for all variants. The timing must perform exactly the same work.
            capacities[i] = reference[i].capacity() * 3 / 2;
        }
        return new Replay(quantum, capacities, arenaIds, sizes, returns, accepted);
    }

    private static final class Replay implements Workload {
        private final int quantum, count;
        private final int[] capacities, arenaIds, sizes, returns;
        private final BufferArena[] pools;
        private final BufferArena.Allocation[] live;
        private final long[] expected;

        Replay(int quantum, int[] capacities, int[] arenaIds, int[] sizes, int[] returns, int count) {
            this.quantum = quantum;
            this.count = count;
            this.capacities = capacities;
            this.arenaIds = arenaIds;
            this.sizes = sizes;
            this.returns = returns;
            pools = new BufferArena[capacities.length];
            live = new BufferArena.Allocation[count];
            expected = new long[pools.length];
            for (int i = 0; i < count; i++) {
                int rounded = (Math.abs(sizes[i]) + quantum - 1) / quantum * quantum;
                expected[arenaIds[i]] += sizes[i] > 0 ? rounded : -rounded;
            }
            validate(execute());
        }

        @Override public void reset() { Arrays.fill(live, null); }

        @Override public long execute() {
            for (int i = 0; i < pools.length; i++) pools[i] = new BufferArena(capacities[i]);
            long result = 0;
            for (int i = 0; i < count; i++) {
                if (sizes[i] < 0) {
                    int slot = returns[i];
                    live[slot].close();
                    live[slot] = null;
                } else {
                    int padded = Math.addExact(sizes[i], quantum - 1) & -quantum;
                    var slot = pools[arenaIds[i]].tryAllocate(padded);
                    if (slot == null) throw new IllegalStateException("Replay ran out of space at event " + i);
                    live[i] = slot;
                    result += slot.offset();
                }
            }
            return result;
        }

        @Override public void validate(long result) {
            for (int i = 0; i < pools.length; i++) {
                if (pools[i].snapshot().allocatedUnits() != expected[i]) throw new IllegalStateException("Wrong occupancy");
            }
        }
    }
}

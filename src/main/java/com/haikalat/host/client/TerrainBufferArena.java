package com.haikalat.host.client;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL45C;

import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.LongToIntFunction;

/** Render-thread GPU replicas with stable element offsets until their source is uploaded again. */
final class TerrainBufferArena {
    static final int INVALID_SOURCE = -1;
    static final int CAPACITY = -2;
    static final int FRAGMENTATION = -3;
    static final int STORAGE_UNAVAILABLE = -4;
    // Epochs are 250 ms in the live renderer. Avoid one reservation attempt per section per frame.
    private static final long GROWTH_RETRY_EPOCHS = 8;
    private static final boolean PROFILE = Boolean.getBoolean("haikalathost.terrainStats");
    private final Int2ObjectOpenHashMap<Slice> resident = new Int2ObjectOpenHashMap<>();
    private final TreeMap<Integer, Integer> freeByOffset = new TreeMap<>();
    // A size-ordered lookup avoids scanning and allocating Map.Entry snapshots on every miss.
    private final TreeSet<Long> freeBySize = new TreeSet<>();
    private final int elementBytes;
    private final int minCapacity;
    private final int maxCapacity;
    // Returns a fresh, owned name even when storage allocation was refused by the driver.
    private final LongToIntFunction allocator;
    private int buffer;
    private long storageVersion;
    private int capacity;
    private int end;
    private int used;
    private long retryGrowthAt = Long.MIN_VALUE;
    private boolean reportedAllocationFailure;
    private long replicaBytes, replicaNs, migrationBytes, growthNs;
    private int growths, rejectedGrowths, sizeQueries, knownSizes;

    TerrainBufferArena(int elementBytes, int minCapacity, int maxCapacity) {
        this(elementBytes, minCapacity, maxCapacity, TerrainBufferArena::allocateStorage);
    }

    TerrainBufferArena(int elementBytes, int minCapacity, int maxCapacity, LongToIntFunction allocator) {
        this.elementBytes = elementBytes;
        this.minCapacity = minCapacity;
        this.maxCapacity = maxCapacity;
        this.allocator = allocator;
    }

    int buffer() {
        return buffer;
    }

    long storageVersion() {
        return storageVersion;
    }

    int size() {
        return resident.size();
    }

    long retryGrowthAt() { return retryGrowthAt; }

    record Profile(long storageBytes, long liveBytes, long replicaBytes, long replicaNs,
                   long migrationBytes, long growthNs, int growths, int rejectedGrowths,
                   int sizeQueries, int knownSizes) {
        String log(String prefix) {
            return prefix + "Storage=" + storageBytes + " " + prefix + "Live=" + liveBytes
                    + " " + prefix + "Replica=" + replicaBytes + " " + prefix + "ReplicaNs=" + replicaNs
                    + " " + prefix + "Migration=" + migrationBytes + " " + prefix + "GrowthNs=" + growthNs
                    + " " + prefix + "Growths=" + growths + " " + prefix + "Rejected=" + rejectedGrowths
                    + " " + prefix + "SizeQueries=" + sizeQueries + " " + prefix + "KnownSizes=" + knownSizes;
        }
    }

    Profile takeProfile() {
        var snapshot = new Profile((long) capacity * elementBytes, (long) used * elementBytes,
                replicaBytes, replicaNs, migrationBytes, growthNs, growths, rejectedGrowths, sizeQueries, knownSizes);
        replicaBytes = replicaNs = migrationBytes = growthNs = 0;
        growths = rejectedGrowths = sizeQueries = knownSizes = 0;
        return snapshot;
    }

    int copy(int source, int count, long epoch) {
        Slice entry = resident.get(source);
        if (entry != null) {
            entry.lastUsed = epoch;
            return entry.count == count ? entry.first : INVALID_SOURCE;
        }
        if (count <= 0 || count > maxCapacity) {
            return count > maxCapacity ? CAPACITY : INVALID_SOURCE;
        }
        if (count > maxCapacity - used) {
            return CAPACITY;
        }
        Long span = freeBySize.ceiling(spanKey(0, count));
        if (span == null && count > maxCapacity - end) {
            return FRAGMENTATION;
        }
        if (span == null && count > capacity - end && epoch < retryGrowthAt) return STORAGE_UNAVAILABLE;
        int sourceBytes = TerrainSourceStorage.knownBytes(source);
        if (sourceBytes < 0) {
            if (PROFILE) sizeQueries++;
            sourceBytes = GL45C.glGetNamedBufferParameteri(source, GL15C.GL_BUFFER_SIZE);
            TerrainSourceStorage.verified(source, sourceBytes);
        } else if (PROFILE) knownSizes++;
        if (sourceBytes != count * elementBytes) {
            return INVALID_SOURCE;
        }
        int first;
        if (span == null) {
            first = end;
            int required = first + count;
            if (required > capacity) {
                if (!tryGrow(required)) {
                    retryGrowthAt = epoch + GROWTH_RETRY_EPOCHS;
                    return STORAGE_UNAVAILABLE;
                }
            }
            end = required;
        } else {
            first = span.intValue();
            int available = (int) (span >>> Integer.SIZE);
            removeSpan(first, available);
            if (available > count) {
                addSpan(first + count, available - count);
            }
        }
        long bytes = (long) count * elementBytes;
        long copyStart = PROFILE ? System.nanoTime() : 0;
        GL45C.glCopyNamedBufferSubData(source, buffer, 0L, (long) first * elementBytes, bytes);
        if (PROFILE) {
            replicaNs += System.nanoTime() - copyStart;
            replicaBytes += bytes;
        }
        resident.put(source, new Slice(first, count, epoch));
        used += count;
        return first;
    }

    void touch(int source, long epoch) {
        Slice slice = resident.get(source);
        if (slice != null) {
            slice.lastUsed = epoch;
        }
    }

    int evictBefore(long epoch) {
        int evicted = 0;
        var entries = resident.int2ObjectEntrySet().fastIterator();
        while (entries.hasNext()) {
            Slice slice = entries.next().getValue();
            if (slice.lastUsed < epoch) {
                entries.remove();
                release(slice);
                evicted++;
            }
        }
        return evicted;
    }

    private static int allocateStorage(long bytes) {
        int name = GL45C.glCreateBuffers();
        if (name == 0) return 0;
        try {
            GL45C.glNamedBufferData(name, bytes, GL15C.GL_STATIC_DRAW);
            return name;
        } catch (RuntimeException | Error failure) {
            GL15C.glDeleteBuffers(name);
            throw failure;
        }
    }

    private boolean tryGrow(int required) {
        int nextCapacity = Math.min(maxCapacity, Math.max(minCapacity, Integer.highestOneBit(required - 1) << 1));
        long bytes = (long) nextCapacity * elementBytes;
        long start = PROFILE ? System.nanoTime() : 0;
        int nextBuffer = allocator.applyAsInt(bytes);
        boolean committed = false;
        try {
            // Never invalidate the old VAO targets, slice table or versions over a missing store.
            // Do not consume the GL error queue (the driver can also report a fatal context failure).
            if (nextBuffer == 0 || GL45C.glGetNamedBufferParameteri64(nextBuffer, GL15C.GL_BUFFER_SIZE) != bytes) {
                if (PROFILE) rejectedGrowths++;
                if (!reportedAllocationFailure) {
                    reportedAllocationFailure = true;
                    LogUtils.getLogger().warn("Haikalat could not reserve {} bytes for a terrain replica; keeping existing storage and drawing uncached sections normally", bytes);
                }
                return false;
            }
            int previous = buffer;
            if (previous != 0 && end > 0) {
                long existingBytes = (long) end * elementBytes;
                GL45C.glCopyNamedBufferSubData(previous, nextBuffer, 0L, 0L, existingBytes);
                if (PROFILE) migrationBytes += existingBytes;
            }
            buffer = nextBuffer;
            storageVersion++;
            capacity = nextCapacity;
            committed = true;
            if (PROFILE) growths++;
            if (previous != 0) GL15C.glDeleteBuffers(previous);
            return true;
        } finally {
            if (!committed && nextBuffer != 0) GL15C.glDeleteBuffers(nextBuffer);
            if (PROFILE) growthNs += System.nanoTime() - start;
        }
    }

    boolean invalidate(int source) {
        Slice released = resident.remove(source);
        if (released == null) {
            return false;
        }
        release(released);
        return true;
    }

    private void release(Slice released) {
        used -= released.count;
        int first = released.first;
        int last = first + released.count;
        var previous = freeByOffset.lowerEntry(first);
        if (previous != null && previous.getKey() + previous.getValue() == first) {
            first = previous.getKey();
            removeSpan(first, previous.getValue());
        }
        Integer next = freeByOffset.get(last);
        if (next != null) {
            removeSpan(last, next);
            last += next;
        }
        if (last == end) {
            end = first;
        } else {
            addSpan(first, last - first);
        }
    }

    private static long spanKey(int first, int count) {
        return ((long) count << Integer.SIZE) | Integer.toUnsignedLong(first);
    }

    private void addSpan(int first, int count) {
        freeByOffset.put(first, count);
        freeBySize.add(spanKey(first, count));
    }

    private void removeSpan(int first, int count) {
        freeByOffset.remove(first);
        freeBySize.remove(spanKey(first, count));
    }

    void clear() {
        if (buffer != 0) {
            GL15C.glDeleteBuffers(buffer);
            buffer = 0;
            storageVersion++;
        }
        resident.clear();
        freeByOffset.clear();
        freeBySize.clear();
        capacity = 0;
        end = 0;
        used = 0;
        retryGrowthAt = Long.MIN_VALUE;
        reportedAllocationFailure = false;
    }

    private static final class Slice {
        final int first;
        final int count;
        long lastUsed;

        Slice(int first, int count, long lastUsed) {
            this.first = first;
            this.count = count;
            this.lastUsed = lastUsed;
        }
    }
}

package com.haikalat.host.renderer.terrain.schedule;

import com.haikalat.host.renderer.terrain.section.Section;
import java.util.Arrays;
import java.util.BitSet;

/** Each visible row belongs to at most one lane. Order within a lane is the visible
 * traversal order, so priority changes do not scan a heap. A shift only invalidates
 * the changed suffix. The turn survives reorders and one-job admission windows. */
final class ReadySections {
    private static final int PLAYER=-3, HOLE=-2, REBUILD=-1;
    private final Lane player = new Lane(), holes = new Lane(), rebuild = new Lane(), ordinary = new Lane();
    private Section[] owners = new Section[256];
    private int consecutiveHoles;
    private int size;

    static int priority(Section s) {
        if (s.urgent) return PLAYER;
        if (!s.compiled && s.neighborsArrived()) return HOLE;
        return s.compiled ? REBUILD : s.row;
    }

    /** A newly unblocked hole can pass one wave of already captured CPU work.
     * Player edits pass a full queue. An old job eventually wins against both. */
    static long rank(long sequence,int workers,int priority) {
        return sequence-switch (priority) {
            case PLAYER -> 4L*workers;
            case HOLE -> workers;
            default -> 0;
        };
    }

    private Lane lane(int priority) {
        return switch (priority) {
            case PLAYER -> player;
            case HOLE -> holes;
            case REBUILD -> rebuild;
            default -> ordinary;
        };
    }

    void add(Section s) {
        int row = s.row, priority = priority(s);
        if (row < 0) throw new IllegalArgumentException("Invisible section");
        if (s.queuedRow >= 0) {
            if (s.queuedRow == row && s.priority == priority) return;
            remove(s);
        }
        if (row >= owners.length) owners = Arrays.copyOf(owners, Integer.highestOneBit(row) << 1);
        Section stale = owners[row];
        if (stale != null) {
            if (stale.row == row) throw new IllegalStateException("Duplicate visible row " + row);
            remove(stale);
        }
        owners[row] = s;
        s.queuedRow = row;
        s.priority = priority;
        lane(priority).add(row);
        size++;
    }

    boolean remove(Section s) {
        int row = s.queuedRow;
        if (row < 0) return false;
        if (owners[row] != s) throw new IllegalStateException("Foreign queue entry");
        lane(s.priority).remove(row);
        forget(row);
        return true;
    }

    private void forget(int row) {
        owners[row].queuedRow = -1;
        owners[row] = null;
        size--;
    }

    Section poll() {
        if (size == 0) return null;
        Lane chosen = player;
        if (chosen.first < 0) {
            Lane regular = rebuild.first >= 0 ? rebuild : ordinary;
            // A new column can unblock a whole strip that has already waited a tick.
            // Serve at most three such rows per rebuild, alternating for small queues.
            int limit = holes.count >= 4 ? 3 : 1;
            if (holes.first < 0 || (regular.first >= 0 && consecutiveHoles >= limit)) {
                consecutiveHoles = 0;
                chosen = regular;
            } else {
                consecutiveHoles = Math.min(3, consecutiveHoles + 1);
                chosen = holes;
            }
        }
        Section section = owners[chosen.first];
        remove(section);
        return section;
    }

    int size() { return size; }
    int readyHoles() { return holes.count; }
    boolean isEmpty() { return size == 0; }
    void clear() { truncate(0); }

    void truncate(int from) {
        if (size == 0) return;
        player.truncate(from);
        holes.truncate(from);
        rebuild.truncate(from);
        ordinary.truncate(from);
    }

    private final class Lane {
        final BitSet rows = new BitSet();
        int first = -1, count;

        void add(int row) {
            rows.set(row);
            count++;
            if (first < 0 || row < first) first = row;
        }

        void remove(int row) {
            rows.clear(row);
            count--;
            if (row == first) first = rows.nextSetBit(row + 1);
        }

        void truncate(int from) {
            int end = rows.length();
            if (end <= from) return;
            for (int i = rows.nextSetBit(from); i >= 0; i = rows.nextSetBit(i+1)) {
                forget(i);
                count--;
            }
            rows.clear(from, end);
            if (first >= from) first = -1;
        }
    }
}

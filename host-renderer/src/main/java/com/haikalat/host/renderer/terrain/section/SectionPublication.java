package com.haikalat.host.renderer.terrain.section;

import com.haikalat.host.renderer.api.input.Cell;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.ArrayList;

/** Game queries see only published flags. Changed columns cost one byte per vertical section. */
public final class SectionPublication {
    private static final byte COMPILED = 1, VISIBLE = 2;
    private final Long2ObjectOpenHashMap<Column> published = new Long2ObjectOpenHashMap<>();
    private final ArrayList<Column> changes = new ArrayList<>();
    private boolean entitiesChanged;

    final class Column {
        private final long key;
        private final int min;
        private final byte[] staging, flags;
        private boolean queued, removed, installed;

        Column(int x, int z, int min, int height) {
            key = Cell.column(x, z);
            this.min = min;
            staging = new byte[height];
            flags = new byte[height];
        }

        void set(int y, boolean visible) {
            int row = y - min;
            byte value = visible ? COMPILED | VISIBLE : COMPILED;
            if (staging[row] == value || removed) return;
            staging[row] = value;
            changed();
        }

        void remove() {
            removed = true;
            changed();
        }

        private void changed() {
            if (queued) return;
            queued = true;
            changes.add(this);
        }

        private void publish() {
            queued = false;
            if (removed) {
                if (installed) published.remove(key, this);
                return;
            }
            System.arraycopy(staging, 0, flags, 0, flags.length);
            if (!installed) {
                published.put(key, this);
                installed = true;
            }
        }
    }

    void entitiesChanged() { entitiesChanged = true; }

    /** Returns whether the packed block-entity positions may have changed. */
    public boolean publish() {
        for (int i = 0; i < changes.size(); i++) changes.get(i).publish();
        changes.clear();
        boolean changed = entitiesChanged;
        entitiesChanged = false;
        return changed;
    }

    private byte flags(int x, int y, int z) {
        var column = published.get(Cell.column(x, z));
        // An unload must stay invisible between draining its notification and publishing the
        // next view, even if a new column has already arrived at the same coordinates.
        if (column == null || column.removed) return 0;
        int row = y - column.min;
        return row < 0 || row >= column.flags.length ? 0 : column.flags[row];
    }

    public boolean compiled(int x, int y, int z) { return (flags(x, y, z) & COMPILED) != 0; }
    public boolean visible(int x, int y, int z) { return (flags(x, y, z) & VISIBLE) != 0; }
}

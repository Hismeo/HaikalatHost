package com.haikalat.host.renderer.api.asset;

import java.util.Arrays;

/** Positioned text. The adapter handles Unicode shaping, the renderer handles world placement and depth. */
public final class GlyphRun {
    public record Glyph(Sprite sprite, float x0, float y0, float x1, float y1, boolean intensity) {}
    public static final class Entry {
        public int key;
        public Glyph glyph;
        public float x, y, bold;
        public int rgba;
        public boolean italic;
    }

    private Entry[] entries = new Entry[16];
    private int size;
    public float width;
    public Glyph background;
    public int backgroundKey;
    public void clear() { size=0; width=0; background=null; backgroundKey=0; }
    public int size() { return size; }
    public Entry get(int i) { return entries[i]; }

    public void add(Glyph glyph, float x, float y, int rgba, float bold, boolean italic) {
        if (size == entries.length) entries=Arrays.copyOf(entries,size*2);
        if (entries[size] == null) entries[size] = new Entry();
        Entry e=entries[size++];
        e.key=0;
        e.glyph=glyph;
        e.x=x;
        e.y=y;
        e.rgba=rgba;
        e.bold=bold;
        e.italic=italic;
    }

    public void addKey(int key, float x, float y, int rgba, float bold, boolean italic) {
        add(null, x, y, rgba, bold, italic);
        entries[size - 1].key = key;
    }

    public void set(GlyphRun line) {
        clear();
        width = line.width;
        backgroundKey = line.backgroundKey;
        background = line.background;
        for (int i = 0; i < line.size; i++) {
            var e = line.get(i);
            add(e.glyph, e.x, e.y, e.rgba, e.bold, e.italic);
            entries[i].key = e.key;
        }
    }
}

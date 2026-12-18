package com.haikalat.host.renderer.api.asset;

import java.util.Arrays;

/** Positioned text. The adapter handles Unicode shaping, the renderer handles world placement and depth. */
public final class GlyphRun {
    public record Glyph(Sprite sprite, float x0, float y0, float x1, float y1, boolean intensity) {}
    public static final class Entry {
        public Glyph glyph;
        public float x, y, bold;
        public int rgba;
        public boolean italic;
    }

    private Entry[] entries = new Entry[16];
    private int size;
    public float width;
    public Glyph background;
    public void clear() { size=0; width=0; background=null; }
    public int size() { return size; }
    public Entry get(int i) { return entries[i]; }

    public void add(Glyph glyph, float x, float y, int rgba, float bold, boolean italic) {
        if (size == entries.length) entries=Arrays.copyOf(entries,size*2);
        if (entries[size] == null) entries[size] = new Entry();
        Entry e=entries[size++];
        e.glyph=glyph;
        e.x=x;
        e.y=y;
        e.rgba=rgba;
        e.bold=bold;
        e.italic=italic;
    }
}

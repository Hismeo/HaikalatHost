package com.haikalat.host.minecraft.model;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.mojang.blaze3d.font.GlyphInfo;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.minecraft.client.gui.font.FontSet;

import java.util.ArrayList;
import java.util.IdentityHashMap;

/** Producer-side font handles. Random substitutions have one identity per occurrence and frame. */
public final class GlyphKeys {
    public static final int WHITE = -1;

    public static final class Binding {
        public final FontSet font;
        public final int codepoint;
        public final GlyphInfo random;
        public boolean resolved;
        public GlyphRun.Glyph glyph;

        Binding(FontSet font, int codepoint, GlyphInfo random) {
            this.font = font;
            this.codepoint = codepoint;
            this.random = random;
        }
    }

    private final IdentityHashMap<FontSet, Int2IntOpenHashMap> fonts = new IdentityHashMap<>();
    private final ArrayList<Binding> fixed = new ArrayList<>(), random = new ArrayList<>();

    int key(FontSet font, int codepoint, GlyphInfo obfuscate) {
        if (obfuscate != null) {
            random.add(new Binding(font, codepoint, obfuscate));
            return -random.size();
        }
        var table = fonts.computeIfAbsent(font, ignored -> new Int2IntOpenHashMap());
        int key = table.get(codepoint);
        if (key != 0) return key;
        fixed.add(new Binding(font, codepoint, null));
        table.put(codepoint, fixed.size());
        return fixed.size();
    }

    public Binding binding(int key) { return key < 0 ? random.get(-key - 1) : fixed.get(key - 1); }
    public void endFrame() { random.clear(); }
}

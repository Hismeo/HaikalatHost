package com.haikalat.host.minecraft.model;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.PlainTextContents;

import java.util.Arrays;

/** A small direct-mapped cache of plain labels, never of mutable components or screen positions. */
public final class LabelCache<T> {
    private record Label<T>(String text, int option, T value) {}
    private final Label<?>[] entries;
    private Object face, atlas, language;
    private double scale;

    public LabelCache(int size) {
        if (Integer.bitCount(size) != 1 || size < 1) throw new IllegalArgumentException();
        entries = new Label<?>[size];
    }

    public static String literal(FormattedText text) {
        if (text instanceof MutableComponent component && component.getClass() == MutableComponent.class
                && component.getContents() instanceof PlainTextContents.LiteralContents literal
                && component.getSiblings().isEmpty() && component.getStyle() == Style.EMPTY) {
            return literal.text();
        }
        return null;
    }

    public boolean accepts(Font font, String text, double guiScale) {
        if (text == null || text.isEmpty() || text.length() > 1024 || text.indexOf('§') >= 0
                || font.getClass() != Font.class || Language.getInstance().getClass() != ClientLanguage.class) return false;
        FontSet set = font.getFontSet(Style.DEFAULT_FONT);
        if (set.getClass() != FontSet.class || set.whiteGlyph() == null) return false;
        // FontSet also replaces its white glyph on an in-place font option reload.
        update(font, set.whiteGlyph(), Language.getInstance(), guiScale);
        return true;
    }

    void update(Object font, Object current, Object locale, double guiScale) {
        if (face == font && atlas == current && language == locale && scale == guiScale) return;
        face = font;
        atlas = current;
        language = locale;
        scale = guiScale;
        Arrays.fill(entries, null);
    }

    private int slot(String text, int option) {
        return (text.hashCode() * 31 + option) & (entries.length - 1);
    }

    @SuppressWarnings("unchecked")
    public T get(String text, int option) {
        var label = entries[slot(text, option)];
        return label != null && label.option == option && label.text.equals(text) ? (T)label.value : null;
    }

    public T put(String text, int option, T value) {
        entries[slot(text, option)] = new Label<>(text, option, value);
        return value;
    }
}

package com.haikalat.host.minecraft.frame;

import com.haikalat.host.bootstrap.GuiGuard;
import com.haikalat.host.minecraft.model.LabelCache;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/** Reuse only measurements. Item state, stack count, effects, clipping and draws stay live. */
public final class GuiLayout {
    private final Minecraft client;
    private final LabelCache<Integer> widths = new LabelCache<>(256);
    private final LabelCache<List<FormattedCharSequence>> paragraphs = new LabelCache<>(32);

    GuiLayout(Minecraft client) { this.client = client; }

    public Integer width(Font font, String text) {
        if (!GuiGuard.text() || font != client.font || !widths.accepts(font, text, client.getWindow().getGuiScale())) return null;
        Integer hit = widths.get(text, 0);
        return hit != null ? hit : widths.put(text, 0, font.width(text));
    }

    public List<FormattedCharSequence> wrap(Font font, FormattedText text, int width) {
        if (!GuiGuard.text() || font != client.font || width <= 0) return null;
        String value = LabelCache.literal(text);
        if (!paragraphs.accepts(font, value, client.getWindow().getGuiScale())) return null;
        var hit = paragraphs.get(value, width);
        return hit != null ? hit : paragraphs.put(value, width, font.split(text, width));
    }
}

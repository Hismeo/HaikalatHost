package com.haikalat.host.minecraft.model;

import com.haikalat.host.bootstrap.GuiGuard;
import com.haikalat.host.renderer.api.asset.GlyphRun;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

/** Measure and position text without baking a glyph or touching the atlas. */
public final class WorldFont {
    private final Minecraft game;
    private final GlyphKeys glyphs;
    private final LabelCache<GlyphRun> labels = new LabelCache<>(128);

    public WorldFont(Minecraft game, GlyphKeys glyphs) {
        this.game = game;
        this.glyphs = glyphs;
    }

    public void name(Component component, GlyphRun run) {
        label(LabelCache.literal(component), component, run);
        run.backgroundKey = glyphs.key(game.font.getFontSet(Style.DEFAULT_FONT), GlyphKeys.WHITE, null);
    }

    public void marker(String text, GlyphRun run) {
        label(text, null, run);
    }

    private void label(String text, Component component, GlyphRun run) {
        boolean plain = GuiGuard.text() && text != null && text.length() <= 128
                && labels.accepts(game.font, text, game.getWindow().getGuiScale());
        if (plain) {
            var hit = labels.get(text, 0);
            if (hit != null) {
                run.set(hit);
                return;
            }
        }
        if (component == null) component = Component.literal(text);
        shape(component.getVisualOrderText(), 0xffffff, run);
        if (plain) {
            // Random keys have frame lifetime. Never store them, even in a modified language.
            for (int i = 0; i < run.size(); i++) if (run.get(i).key < 0) return;
            var copy = new GlyphRun();
            copy.set(run);
            labels.put(text, 0, copy);
        }
    }

    public void shape(FormattedCharSequence sequence, int color, GlyphRun run) {
        run.clear();
        sequence.accept((index, style, cp) -> {
            var font = game.font.getFontSet(style.getFont());
            var info = font.getGlyphInfo(cp, false);
            int key = glyphs.key(font, cp, style.isObfuscated() && cp != 32 ? info : null);
            int rgb = style.getColor() == null ? color : style.getColor().getValue();
            run.addKey(key, run.width, 0, Assets.rgba(rgb | 0xff000000),
                    style.isBold() ? info.getBoldOffset() : 0, style.isItalic());
            run.width += info.getAdvance(style.isBold());
            return true;
        });
    }
}

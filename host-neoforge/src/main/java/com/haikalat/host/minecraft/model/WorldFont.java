package com.haikalat.host.minecraft.model;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

/** Measure and position text without baking a glyph or touching the atlas. */
public final class WorldFont {
    private final Minecraft game;
    private final GlyphKeys glyphs;

    public WorldFont(Minecraft game, GlyphKeys glyphs) {
        this.game = game;
        this.glyphs = glyphs;
    }

    public void name(FormattedCharSequence sequence, GlyphRun run) {
        shape(sequence, 0xffffff, run);
        run.backgroundKey = glyphs.key(game.font.getFontSet(Style.DEFAULT_FONT), GlyphKeys.WHITE, null);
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

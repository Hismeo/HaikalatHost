package com.haikalat.host.minecraft.model;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.asset.Sprite;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.client.gui.font.glyphs.EmptyGlyph;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.FormattedCharSequence;
import java.util.IdentityHashMap;

public final class WorldFont {
    private final Minecraft game;
    private final IdentityHashMap<BakedGlyph,GlyphRun.Glyph> glyphs=new IdentityHashMap<>();

    public WorldFont(Minecraft game) { this.game=game; }

    private GlyphRun.Glyph load(BakedGlyph glyph) {
        var material = glyph.renderType(Font.DisplayMode.NORMAL);
        if (!(material instanceof RenderType.CompositeRenderType type)) return null;
        var texture = type.state.textureState.cutoutTexture().orElse(null);
        if (texture==null) return null;
        int id = game.getTextureManager().getTexture(texture).getId();
        return new GlyphRun.Glyph(new Sprite(id,glyph.u0,glyph.v0,glyph.u1,glyph.v1),glyph.left,glyph.up,
                glyph.right,glyph.down,material==RenderType.textIntensity(texture));
    }

    public void name(FormattedCharSequence sequence, GlyphRun run) {
        shape(sequence,0xffffff,run);
        var white=game.font.getFontSet(net.minecraft.network.chat.Style.DEFAULT_FONT).whiteGlyph();
        run.background=glyphs.computeIfAbsent(white,this::load);
    }

    public void shape(FormattedCharSequence sequence, int color, GlyphRun run) {
        run.clear();
        sequence.accept((idx,style,cp) -> {
            var font=game.font.getFontSet(style.getFont());
            var info=font.getGlyphInfo(cp,false);
            var glyph=style.isObfuscated() && cp!=32 ? font.getRandomGlyph(info) : font.getGlyph(cp);
            if (!(glyph instanceof EmptyGlyph)) {
                var sprite=glyphs.computeIfAbsent(glyph,this::load);
                int rgb=style.getColor()==null ? color : style.getColor().getValue();
                if (sprite!=null) run.add(sprite,run.width,0,Assets.rgba(rgb|0xff000000),
                        style.isBold()?info.getBoldOffset():0,style.isItalic());
            }
            run.width+=info.getAdvance(style.isBold());
            return true;
        });
    }
}

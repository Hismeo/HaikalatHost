package com.haikalat.host.minecraft.blaze3d;

import com.haikalat.host.minecraft.model.GlyphKeys;
import com.haikalat.host.minecraft.model.TextureKeys;
import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.asset.Sprite;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.client.gui.font.glyphs.EmptyGlyph;
import net.minecraft.client.renderer.RenderType;

//TODO BETTER? Custom implementation with Haikalat Core.
/** FontSet.getGlyph may allocate a texture and upload pixels. Resolve it only during playback. */
final class GlyphAtlas {
    private GlyphAtlas() {}

    static GlyphRun.Glyph resolve(GlyphKeys.Binding key, TextureKeys textures) {
        if (!key.resolved) {
            var font = key.font;
            var glyph = key.random != null ? font.getRandomGlyph(key.random)
                    : key.codepoint == GlyphKeys.WHITE ? font.whiteGlyph() : font.getGlyph(key.codepoint);
            key.glyph = sample(glyph, textures);
            key.resolved = true;
        }
        return key.glyph;
    }

    private static GlyphRun.Glyph sample(BakedGlyph glyph, TextureKeys textures) {
        if (glyph instanceof EmptyGlyph) return null;
        var material = glyph.renderType(Font.DisplayMode.NORMAL);
        if (!(material instanceof RenderType.CompositeRenderType type)) return null;
        var texture = type.state.textureState.cutoutTexture().orElse(null);
        if (texture == null) return null;
        var sprite = new Sprite(textures.key(texture), glyph.u0, glyph.v0, glyph.u1, glyph.v1);
        return new GlyphRun.Glyph(sprite, glyph.left, glyph.up, glyph.right, glyph.down,
                material == RenderType.textIntensity(texture));
    }
}

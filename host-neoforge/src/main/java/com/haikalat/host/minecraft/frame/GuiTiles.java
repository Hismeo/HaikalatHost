package com.haikalat.host.minecraft.frame;

import com.haikalat.host.bootstrap.GuiGuard;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/** One atlas, one pose, one scissor and one draw for the adjacent tiles of one sprite.
 * Never keep an open buffer across a vanilla call, a layer boundary or a callback. */
public final class GuiTiles {
    private GuiTiles() {}

    @FunctionalInterface
    interface Tile {
        void emit(int x, int y, int width, int height);
    }

    static boolean eligible(int width, int height, int tileWidth, int tileHeight) {
        if (width <= 0 || height <= 0 || tileWidth <= 0 || tileHeight <= 0) return false;
        long tiles = (1L + (width - 1) / tileWidth) * (1L + (height - 1) / tileHeight);
        return tiles > 1 && tiles <= 1024;
    }

    static void visit(int width, int height, int tileWidth, int tileHeight, Tile tile) {
        for (int x = 0; x < width;) {
            int w = Math.min(tileWidth, width - x);
            for (int y = 0; y < height;) {
                int h = Math.min(tileHeight, height - y);
                tile.emit(x, y, w, h);
                y += h;
            }
            x += w;
        }
    }

    public static boolean draw(GuiGraphics graphics, TextureAtlasSprite sprite, int x, int y, int z,
                               int width, int height, int u, int v, int tw, int th, int sw, int sh) {
        if (!GuiGuard.tiles() || !eligible(width, height, tw, th) || sw <= 0 || sh <= 0
                || sprite.getClass() != TextureAtlasSprite.class || graphics.getClass() != GuiGraphics.class) return false;
        float left = sprite.getU((float)u / sw), top = sprite.getV((float)v / sh);
        RenderSystem.setShaderTexture(0, sprite.atlasLocation());
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        var pose = graphics.pose().last().pose();
        var buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        visit(width, height, tw, th, (dx, dy, w, h) -> {
            float right = sprite.getU((float)(u + w) / sw), bottom = sprite.getV((float)(v + h) / sh);
            int x0 = x + dx, y0 = y + dy, x1 = x0 + w, y1 = y0 + h;
            buffer.addVertex(pose, x0, y0, z).setUv(left, top);
            buffer.addVertex(pose, x0, y1, z).setUv(left, bottom);
            buffer.addVertex(pose, x1, y1, z).setUv(right, bottom);
            buffer.addVertex(pose, x1, y0, z).setUv(right, top);
        });
        BufferUploader.drawWithShader(buffer.buildOrThrow());
        return true;
    }
}

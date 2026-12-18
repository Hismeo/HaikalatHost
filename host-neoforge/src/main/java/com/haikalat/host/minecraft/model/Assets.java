package com.haikalat.host.minecraft.model;

import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.input.Cell.Face;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;

public final class Assets {
    private static final Face[] NORMALS={Face.DOWN,Face.UP,Face.NORTH,Face.SOUTH,Face.WEST,Face.EAST};
    public static Face face(Direction direction) { return NORMALS[direction.ordinal()]; }
    public static Sprite sprite(TextureAtlasSprite s, int texture) {
        return s == null ? null : new Sprite(texture,s.getU0(),s.getV0(),s.getU1(),s.getV1());
    }
    public static int rgba(int argb) { return argb & 0xff00ff00 | (argb & 255)<<16 | argb>>>16 & 255; }
    private Assets() {}
}

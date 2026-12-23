package com.haikalat.host.renderer.api.input;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.asset.Part;
import com.haikalat.host.renderer.api.asset.ItemMesh;
import com.haikalat.host.renderer.api.asset.Sprite;
import org.joml.Matrix4fc;

public interface BlockEntityBatch {
    //TODO 这就定死吗 有多少方块实体啊 啊大哥你知道模组里有多少方块实体吗
    enum Kind { CHEST, SIGN, BEACON, BED, BELL, SHULKER_BOX, ENCHANTING_TABLE, LECTERN, DECORATED_POT, BANNER, CAMPFIRE, CONDUIT, SKULL, EMPTY, EXTENSION }

    final class Book {
        public Part root, leftCover, rightCover, leftPages, rightPages, first, second;
        public int time;
        public float oldRotation, rotation, oldFlip, flip, oldOpen, open;
    }

    final class Pot {
        /** Neck, top, bottom, front, back, left and right. */
        public final Part[] parts = new Part[7];
        public final Sprite[] sides = new Sprite[4];
        public boolean positive;
        public long elapsed;
        public int duration;
    }

    final class Banner {
        public Part pole, bar, cloth;
        public long time;
        public int count;
        public final Sprite[] patterns = new Sprite[17];
        public final int[] tints = new int[17];
    }

    record SkullShape(Part root, Part head, Part jaw, Part leftEar, Part rightEar) {}
    final class Skull {
        public SkullShape shape;
        public boolean dragon, translucent;
        public int texture;
        public float animation;
    }

    final class Conduit {
        public boolean active;
        public int time;
        public float rotation, yaw, pitch;
        public Part shell, cage, wind, eye;
        public Sprite casing, open, closed, horizontal, vertical, activeCasing;
        public boolean hunting;
    }

    final class Side {
        public final GlyphRun[] lines={new GlyphRun(),new GlyphRun(),new GlyphRun(),new GlyphRun()};
        public boolean glowing;
    }

    final class State {
        public Kind kind;
        public int x,y,z,light,damageTexture;
        public float minX,minY,minZ,maxX,maxY,maxZ;
        public boolean unbounded,outline,standing,hanging;
        public float angle,open;
        public Cell.Face facing;
        public float swingTime;
        public Part body,lid,lock;
        public Sprite material;
        public int itemSlots, itemDirection;
        public final Skull skull = new Skull();
        public final Conduit conduit = new Conduit();
        public final Banner banner = new Banner();
        public final Book book = new Book();
        public final Pot pot = new Pot();
        public final Side front=new Side(), back=new Side();
        public int lineHeight;
        public float beamTime;
        public int beamTexture,beams;
        public int[] height=new int[4], color=new int[4];
    }

    boolean lookup(long packedPosition, boolean global, State state);
    void sample(State state);
    /** One occupied item slot can require an external model without yielding the entire block. */
    boolean item(int index, ItemMesh mesh);
    void itemExtension(State state, Matrix4fc base, Matrix4fc item);
    void extension(State state, Matrix4fc transform);
}

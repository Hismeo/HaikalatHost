package com.haikalat.host.minecraft.section;

import java.util.Arrays;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;

/**
 * A read-only light layer can be shared by several overlapping captures. Compare its bytes
 * even on a cache hit: the level may expose a queued layer that was edited in place.
 * The cache retains only owned snapshots. Collisions and replacement never mutate worker data.
 */
final class LightSnapshots {
    static int packed(DataLayer block,DataLayer sky,boolean flatSky,int defaultSky,int address,int emission) {
        int x = address & 15, z = (address >>> 4) & 15, y = (address >>> 8) & 15;
        int brightness = block == null ? 0 : block.get(x,y,z);
        int daylight = sky == null ? defaultSky : sky.get(x,flatSky ? 0 : y,z);
        return Math.max(brightness,emission)<<4 | daylight<<20;
    }

    private static final byte[] DARK = new byte[DataLayer.SIZE];
    private static final byte[] BRIGHT = new byte[DataLayer.SIZE];
    static { Arrays.fill(BRIGHT,(byte)-1); }
    private final DataLayer[] uniform = new DataLayer[16];
    private final DataLayer[] recent = new DataLayer[1024];

    /** A gap sees the bottom row of the next populated layer. Its upper neighbour already
     * resolved the same search, including a miss. Only borrowed within this capture round. */
    DataLayer inheritedSky(Region.Part above,LayerLightEventListener sky,SectionPos pos,int top) {
        if (above!=null) return above.sky();
        for (int y=pos.y()+1; y<=top; y++) {
            DataLayer next=sky.getDataLayerData(SectionPos.of(pos.x(),y,pos.z()));
            if (next!=null) return copy(next);
        }
        return null;
    }

    private DataLayer uniform(int value) {
        if (uniform[value] == null) uniform[value] = new DataLayer(value);
        return uniform[value];
    }

    DataLayer copy(DataLayer source) {
        if (source == null) return null;
        if (source.isDefinitelyHomogenous()) return uniform(source.get(0,0,0));
        // Network updates can expand an entirely dark or fully lit layer to 2048 bytes.
        byte[] bytes=source.getData();
        if (bytes[0]==bytes[bytes.length-1]) {
            if (bytes[0]==0 && Arrays.equals(DARK,bytes)) return uniform(0);
            if (bytes[0]==-1 && Arrays.equals(BRIGHT,bytes)) return uniform(15);
        }
        int slot = System.identityHashCode(source) & (recent.length-1);
        DataLayer previous = recent[slot];
        if (previous != null && Arrays.equals(previous.getData(),bytes)) return previous;
        return recent[slot] = source.copy();
    }
}

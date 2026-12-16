package com.haikalat.host.frontend.scene;

import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.Direction;

import java.util.BitSet;

/** Adapter between the stock VisGraph and the worker-local section flood fill. */
public final class SectionVisibility {
    private static final Direction[] FACES = {
            Direction.WEST, Direction.EAST, Direction.NORTH, Direction.SOUTH, Direction.DOWN, Direction.UP
    };
    private static final ThreadLocal<SectionFlood> FLOOD = ThreadLocal.withInitial(SectionFlood::new);

    private SectionVisibility() {}

    public static VisibilitySet resolve(BitSet visited, int empty) {
        VisibilitySet result = new VisibilitySet();
        // Use the actual counter. Duplicate setOpaque calls need not match bitSet.cardinality().
        if (4096 - empty < 256) {
            result.setAll(true);
            return result;
        }
        if (empty == 0) return result;
        long connected = FLOOD.get().resolve(visited);
        for (int a = 0; a < 6; a++, connected >>>= 6) {
            // VisibilitySet.set writes both directions, including the diagonal.
            for (int b = (int) connected & 63 & (-1 << a); b != 0; b &= b - 1) {
                result.set(FACES[a], FACES[Integer.numberOfTrailingZeros(b)], true);
            }
        }
        return result;
    }
}

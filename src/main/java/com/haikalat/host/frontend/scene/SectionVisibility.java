package com.haikalat.host.frontend.scene;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.Direction;

import java.util.BitSet;
import java.util.concurrent.atomic.LongAdder;

/** Adapter between the stock VisGraph and the worker-local section flood fill. */
public final class SectionVisibility {
    public interface Path {
        void haikalatHost$visited();
        boolean haikalatHost$opens(Direction source);
    }

    private static final Direction[] DIRECTIONS = Direction.values();
    private static final LongAdder REVISITS = new LongAdder();

    public static void revisited() { REVISITS.increment(); }
    public static long revisits() { return REVISITS.sum(); }

    /** The graph stores travel directions. The entry face is opposite the direction of travel. */
    public static boolean opens(CompiledSection mesh, int sources, int travelled, Direction next) {
        // EMPTY already connects every face. UNCOMPILED will notify the graph on publication.
        if (mesh == CompiledSection.EMPTY || mesh == CompiledSection.UNCOMPILED) return false;
        for (Direction exit : DIRECTIONS) {
            if ((travelled & 1 << exit.getOpposite().ordinal()) != 0
                    || !mesh.facesCanSeeEachother(next.getOpposite(), exit)) continue;
            int prior = sources;
            while (prior != 0) {
                Direction entry = DIRECTIONS[Integer.numberOfTrailingZeros(prior)].getOpposite();
                if (mesh.facesCanSeeEachother(entry, exit)) break;
                prior &= prior - 1;
            }
            if (prior == 0) return true;
        }
        return false;
    }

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

package com.haikalat.host.frontend.scene;

import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.mixin.SimpleModelAccess;
import com.haikalat.host.mixin.WeightedModelAccess;
import it.unimi.dsi.fastutil.objects.Reference2ByteOpenHashMap;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.client.resources.model.WeightedBakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.LongAdder;

/** A single-use cursor over a section snapshot, in BlockPos.betweenClosed order (X, Y, Z). */
public final class SectionCells implements Iterable<BlockPos>, Iterator<BlockPos> {
    public interface Occlusion {
        void haikalatHost$opaqueRow(int y, int z, int bits);
    }

    private static final byte OTHER = 1, CUBE = 2;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState CAVE = Blocks.CAVE_AIR.defaultBlockState();
    private static final BlockState VOID = Blocks.VOID_AIR.defaultBlockState();
    private static final ThreadLocal<SectionCells> SPARE = new ThreadLocal<>();
    private static final LongAdder SCANS = new LongAdder(), AIR_CELLS = new LongAdder(), ENCLOSED = new LongAdder();
    private final BlockState[] states = new BlockState[4096];
    private final int[] pending = new int[256], cubes = new int[256];
    private final Reference2ByteOpenHashMap<BlockState> kinds = new Reference2ByteOpenHashMap<>();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private int x0, y0, z0, row, index;

    private SectionCells() {}

    public static long scans() { return SCANS.sum(); }
    public static long air() { return AIR_CELLS.sum(); }
    public static long enclosed() { return ENCLOSED.sum(); }

    public static SectionCells read(BlockPos origin, RenderChunkRegion region, BlockRenderDispatcher renderer, Occlusion graph) {
        var cells = SPARE.get();
        // Nested compiles must never overwrite an active cursor. On an exceptional exit
        // the active scratch becomes collectible with the task, outside the thread local.
        if (cells == null) cells = new SectionCells();
        else SPARE.set(null);
        cells.x0 = origin.getX();
        cells.y0 = origin.getY();
        cells.z0 = origin.getZ();
        cells.row = 0;
        cells.scan(region, renderer, graph);
        return cells;
    }

    private void scan(RenderChunkRegion region, BlockRenderDispatcher renderer, Occlusion graph) {
        int air = 0, enclosed = 0;
        for (int r = 0; r < 256; r++) {
            int y = y0 + (r & 15), z = z0 + (r >> 4), live = 0, solid = 0;
            for (int x = 0; x < 16; x++) {
                var state = region.getBlockState(cursor.set(x0 + x, y, z));
                // A modded isAir() state may still contribute geometry or a block entity.
                if (state == AIR || state == CAVE || state == VOID) continue;
                states[(r << 4) | x] = state;
                live |= 1 << x;
                byte kind = kinds.getByte(state);
                if (kind == 0) {
                    kind = ordinaryCube(state, region, renderer) ? CUBE : OTHER;
                    kinds.put(state, kind);
                }
                if (kind == CUBE) solid |= 1 << x;
            }
            pending[r] = live;
            cubes[r] = solid;
            if (HostOptions.TERRAIN_STATS) air += 16 - Integer.bitCount(live);
        }
        kinds.clear();
        // Never assume anything beyond this snapshot's 16^3 center. A retained cell
        // still gets all normal per-position callbacks, in the original order.
        for (int z = 1; z < 15; z++) {
            for (int y = 1; y < 15; y++) {
                int r = z * 16 + y;
                int line = cubes[r];
                int hidden = line & (line << 1) & (line >>> 1) & cubes[r - 1] & cubes[r + 1]
                        & cubes[r - 16] & cubes[r + 16];
                if (hidden == 0) continue;
                pending[r] &= ~hidden;
                graph.haikalatHost$opaqueRow(y, z, hidden);
                if (HostOptions.TERRAIN_STATS) enclosed += Integer.bitCount(hidden);
            }
        }
        if (HostOptions.TERRAIN_STATS) {
            SCANS.increment();
            AIR_CELLS.add(air);
            ENCLOSED.add(enclosed);
        }
    }

    private boolean ordinaryCube(BlockState state, RenderChunkRegion region, BlockRenderDispatcher renderer) {
        var block = state.getBlock();
        if ((block.getClass() != Block.class && block.getClass() != RotatedPillarBlock.class)
                || block.hasDynamicShape() || !state.isSolidRender(region, cursor)
                || state.hasBlockEntity() || !state.getFluidState().isEmpty()) return false;
        var model = renderer.getBlockModel(state);
        if (model.getClass() != WeightedBakedModel.class) return directional(model);
        if (!(model instanceof WeightedModelAccess weighted)) return false;
        // All choices must be safe. Never sample a random variant or consume the compiler RNG.
        var variants = weighted.haikalatHost$variants();
        for (int i = 0; i < variants.size(); i++) {
            if (!directional(variants.get(i).data())) return false;
        }
        return !variants.isEmpty();
    }

    private static boolean directional(BakedModel model) {
        return model.getClass() == SimpleBakedModel.class && model instanceof SimpleModelAccess simple
                && simple.haikalatHost$unculled().isEmpty();
    }

    @Override public Iterator<BlockPos> iterator() { return this; }

    @Override public boolean hasNext() {
        while (row < 256 && pending[row] == 0) row++;
        if (row < 256) return true;
        if (row == 256) {
            row++;
            Arrays.fill(states, null);
            SPARE.set(this);
        }
        return false;
    }

    @Override public BlockPos next() {
        if (!hasNext()) throw new NoSuchElementException();
        int bits = pending[row], x = Integer.numberOfTrailingZeros(bits);
        pending[row] = bits & (bits - 1);
        index = (row << 4) | x;
        return cursor.set(x0 + x, y0 + (row & 15), z0 + (row >> 4));
    }

    public BlockState current() { return states[index]; }
}

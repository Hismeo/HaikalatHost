package com.haikalat.host.minecraft.section;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Arrays;

/** Per-worker face queries over the same 18³ halo used by lighting and mesh construction. */
final class FaceVisibility {
    private final BlockPos.MutableBlockPos adjacent = new BlockPos.MutableBlockPos();
    private final VoxelShape[] front = new VoxelShape[1024], back = new VoxelShape[1024];
    private final boolean[] exposed = new boolean[1024];

    boolean visible(Region region, BlockState state, BlockPos pos, Direction side, int neighborCell) {
        var neighbor = region.stateAt(neighborCell);
        if (state.skipRendering(neighbor,side)) return false;
        // Both extension hooks may depend on the world. Always evaluate them at the
        // actual position, even when two blocks reuse the exact same shape pair.
        adjacent.setWithOffset(pos,side);
        var reverse = side.getOpposite();
        if (neighbor.hidesNeighborFace(region,adjacent,state,reverse) && state.supportsExternalFaceHiding()) return false;
        if (!neighbor.canOcclude()) return true;
        var a = state.getFaceOcclusionShape(region,pos,side);
        if (a.isEmpty()) return true;
        var b = neighbor.getFaceOcclusionShape(region,adjacent,reverse);
        if (a == b) return false;
        if (b.isEmpty()) return true;
        if (state.getBlock().hasDynamicShape() || neighbor.getBlock().hasDynamicShape()) {
            return Shapes.joinIsNotEmpty(a,b,BooleanOp.ONLY_FIRST);
        }
        return uncovered(a,b);
    }

    boolean uncovered(VoxelShape a, VoxelShape b) {
        int slot = (System.identityHashCode(a) * 31 + System.identityHashCode(b)) & (front.length-1);
        if (front[slot] == a && back[slot] == b) return exposed[slot];
        boolean visible = Shapes.joinIsNotEmpty(a,b,BooleanOp.ONLY_FIRST);
        front[slot] = a;
        back[slot] = b;
        return exposed[slot] = visible;
    }

    void reset() {
        Arrays.fill(front,null);
        Arrays.fill(back,null);
    }
}

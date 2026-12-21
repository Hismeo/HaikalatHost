package com.haikalat.host.minecraft.section;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.IdentityHashMap;

/** Only known vanilla states with local shape, light and face predicates. A model
 * must independently pass the fixed-geometry check on a real lookup. Assign a
 * different value to every connection state, including each pane direction. */
final class EditMaterials {
    private static final IdentityHashMap<BlockState,Integer> IDS=new IdentityHashMap<>();
    static {
        // The three air states use IDs 1..3. Bits 8..19 are free between light nibbles.
        for (Block block:new Block[]{
                Blocks.STONE, Blocks.DIRT, Blocks.COBBLESTONE, Blocks.STONE_BRICKS, Blocks.OAK_PLANKS,
                Blocks.IRON_BLOCK, Blocks.GOLD_BLOCK, Blocks.EMERALD_BLOCK, Blocks.DIAMOND_BLOCK,
                Blocks.GLASS, Blocks.GLASS_PANE, Blocks.IRON_BARS, Blocks.TINTED_GLASS,
                Blocks.WHITE_STAINED_GLASS, Blocks.WHITE_STAINED_GLASS_PANE,
                Blocks.ORANGE_STAINED_GLASS, Blocks.ORANGE_STAINED_GLASS_PANE,
                Blocks.MAGENTA_STAINED_GLASS, Blocks.MAGENTA_STAINED_GLASS_PANE,
                Blocks.LIGHT_BLUE_STAINED_GLASS, Blocks.LIGHT_BLUE_STAINED_GLASS_PANE,
                Blocks.YELLOW_STAINED_GLASS, Blocks.YELLOW_STAINED_GLASS_PANE,
                Blocks.LIME_STAINED_GLASS, Blocks.LIME_STAINED_GLASS_PANE,
                Blocks.PINK_STAINED_GLASS, Blocks.PINK_STAINED_GLASS_PANE,
                Blocks.GRAY_STAINED_GLASS, Blocks.GRAY_STAINED_GLASS_PANE,
                Blocks.LIGHT_GRAY_STAINED_GLASS, Blocks.LIGHT_GRAY_STAINED_GLASS_PANE,
                Blocks.CYAN_STAINED_GLASS, Blocks.CYAN_STAINED_GLASS_PANE,
                Blocks.PURPLE_STAINED_GLASS, Blocks.PURPLE_STAINED_GLASS_PANE,
                Blocks.BLUE_STAINED_GLASS, Blocks.BLUE_STAINED_GLASS_PANE,
                Blocks.BROWN_STAINED_GLASS, Blocks.BROWN_STAINED_GLASS_PANE,
                Blocks.GREEN_STAINED_GLASS, Blocks.GREEN_STAINED_GLASS_PANE,
                Blocks.RED_STAINED_GLASS, Blocks.RED_STAINED_GLASS_PANE,
                Blocks.BLACK_STAINED_GLASS, Blocks.BLACK_STAINED_GLASS_PANE
        }) {
            for (var state:block.getStateDefinition().getPossibleStates()) IDS.put(state,4+IDS.size());
        }
        if (IDS.size()+3>4095) throw new IllegalStateException("Edit material overflow");
    }

    static int id(BlockState state,FixedModelSet models) {
        var id=IDS.get(state);
        if (id==null || state.hasOffsetFunction() || state.hasBlockEntity()
                || !state.getFluidState().isEmpty() || !models.local()) return -1;
        return id;
    }

    private EditMaterials() {}
}

package com.haikalat.host.minecraft.section;

import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.SingleValuePalette;

import java.util.Arrays;

/** Immutable lookup-only copy of a standard block palette. It has no resize handler,
 * reverse registry, write lock or pointer to the live chunk. Nonstandard implementations
 * retain their own copy and indexing rules. */
final class FrozenBlocks {
    private final BlockState[] palette;
    private final long[] words;
    private final int bits, perWord, mask;
    private final PalettedContainer<BlockState> custom;

    private FrozenBlocks(BlockState[] palette, long[] words, int bits, PalettedContainer<BlockState> custom) {
        this.palette = palette;
        this.words = words;
        this.bits = bits;
        this.perWord = bits == 0 ? 0 : 64 / bits;
        this.mask = (1 << bits) - 1;
        this.custom = custom;
    }

    BlockState get(int index) {
        if (custom != null) return custom.get(index & 15, index >>> 8, (index >>> 4) & 15);
        if (bits == 0) return palette[0];
        int word = index / perWord;
        return palette[(int)(words[word] >>> ((index - word*perWord) * bits)) & mask];
    }

    int choices() { return custom==null ? palette.length : 0; }
    BlockState choice(int index) { return palette[index]; }

    private static boolean air(BlockState state) {
        return state==Blocks.AIR.defaultBlockState() || state==Blocks.CAVE_AIR.defaultBlockState()
                || state==Blocks.VOID_AIR.defaultBlockState();
    }

    /** Never invoke a callback to classify an unused palette entry. */
    boolean local(java.util.Set<BlockState> verified) {
        if (custom!=null) return false;
        // Pane connections can leave unused states behind. Only in that case
        // inspect the packed indices, including the partial final word.
        long[] unknown=null;
        for (int i=0;i<palette.length;i++) {
            var state=palette[i];
            if (air(state) || verified.contains(state)) continue;
            if (bits==0) return false;
            if (unknown==null) unknown=new long[(palette.length+63)>>>6];
            unknown[i>>>6]|=1L<<i;
        }
        return unknown==null || unused(words,bits,unknown);
    }

    static boolean unused(long[] words,int bits,long[] unknown) {
        int count=0, perWord=64/bits, mask=(1<<bits)-1;
        for (long word:words) {
            int end=Math.min(count+perWord,4096);
            while (count<end) {
                int index=(int)word&mask;
                if ((unknown[index>>>6] & (1L<<index))!=0) return false;
                count++;
                word>>>=bits;
            }
        }
        return true;
    }

    int footprint() {
        return bits==0 ? CellAddress.ALL : CellAddress.footprint(i -> !air(get(i)));
    }

    /** The center is scanned in full. Decode it sequentially, skipping the padding
     * at the high end of each storage word. Neighbours remain lazily addressed. */
    void decode(BlockState[] cells,int[] flags,int[] byChoice) {
        if (custom != null) return;
        if (bits == 0) {
            for (int i=0; i<4096; i+=16) {
                int start = CellAddress.interior(i);
                Arrays.fill(cells,start,start+16,palette[0]);
                Arrays.fill(flags,start,start+16,byChoice[0]);
            }
            return;
        }
        int index = 0;
        for (long word : words) {
            int end = Math.min(index + perWord, 4096);
            while (index < end) {
                int cell=CellAddress.interior(index++);
                int value=(int)word & mask;
                cells[cell]=palette[value];
                flags[cell]=byChoice[value];
                word >>>= bits;
            }
        }
    }

    static final class Cache {
        // Bounded per world. The slot only predicts a hit. Both the palette entries
        // and the complete bit array must still match, even for the very same object.
        private final FrozenBlocks[] recent = new FrozenBlocks[1024];

        FrozenBlocks capture(PalettedContainer<BlockState> source, int x, int y, int z) {
            if (source.getClass() != PalettedContainer.class) return fallback(source);
            var data = source.data;
            var storage = data.storage();
            var palette = data.palette();
            if (storage.getSize() != 4096) return fallback(source);
            int slot = (x*0x9e3779b9 + y*0x85ebca6b + z*0xc2b2ae35) >>> 22;
            FrozenBlocks old = recent[slot];
            if (storage.getClass() == ZeroBitStorage.class && palette.getClass() == SingleValuePalette.class) {
                BlockState value = palette.valueFor(0);
                if (old != null && old.bits == 0 && old.palette[0] == value) return old;
                return recent[slot] = new FrozenBlocks(new BlockState[]{value}, null, 0, null);
            }
            if (storage.getClass() != SimpleBitStorage.class
                    || palette.getClass() != LinearPalette.class && palette.getClass() != HashMapPalette.class) {
                return fallback(source);
            }
            int bits = storage.getBits();
            if (bits < 4 || bits > 8) return fallback(source);
            long[] words = storage.getRaw();
            int count = palette.getSize();
            if (words.length != Math.ceilDiv(4096,64/bits) || count <= 0 || count > (1 << bits)) return fallback(source);
            boolean samePalette = old != null && matches(old.palette, palette, count);
            boolean sameWords = old != null && old.bits == bits && Arrays.equals(old.words,words);
            if (samePalette && sameWords) return old;
            BlockState[] values;
            if (samePalette) values = old.palette;
            else {
                values = new BlockState[count];
                for (int i=0; i<count; i++) values[i] = palette.valueFor(i);
            }
            return recent[slot] = new FrozenBlocks(values, sameWords ? old.words : words.clone(), bits, null);
        }

        private static boolean matches(BlockState[] previous, Palette<BlockState> palette, int count) {
            if (previous.length != count) return false;
            for (int i=0; i<count; i++) if (previous[i] != palette.valueFor(i)) return false;
            return true;
        }

        private static FrozenBlocks fallback(PalettedContainer<BlockState> source) {
            return new FrozenBlocks(null,null,0,source.copy());
        }
    }
}

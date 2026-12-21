package com.haikalat.host.minecraft.section;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FrozenBlocksTest {
    @Test void unusedConnectionStatesNeverIncludePaddingOrMissTheLastCell() {
        for (int bits=4;bits<=8;bits++) {
            int n=64/bits, high=(1<<bits)-1;
            long[] words=new long[Math.ceilDiv(4096,n)];
            for (int i=0;i<4096;i++) words[i/n]|=1L<<((i%n)*bits);
            var unknown=new long[4];
            unknown[0]=1; // Padding contains zeroes but no cell points at palette slot zero.
            unknown[high>>>6]|=1L<<high;
            assertTrue(FrozenBlocks.unused(words,bits,unknown));
            words[4095/n]|=(long)high<<((4095%n)*bits);
            assertFalse(FrozenBlocks.unused(words,bits,unknown));
            words[4095/n]&=~((long)high<<((4095%n)*bits));
            assertFalse(FrozenBlocks.unused(words,bits,unknown));
        }
    }
}

package com.haikalat.host.minecraft.section;

import net.minecraft.client.resources.model.MultiPartBakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.util.random.WeightedEntry;
import net.minecraft.util.random.WeightedRandom;
import net.neoforged.neoforge.client.RenderTypeGroup;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FixedModelSetTest {
    @Test void multipartCacheRejectsCustomChildrenWithoutCallingSelectors() {
        var plain = new SimpleBakedModel(List.of(), Map.of(), true, false, true,
                null, null, null, RenderTypeGroup.EMPTY);
        var dynamic = new SimpleBakedModel(List.of(), Map.of(), true, false, true,
                null, null, null, RenderTypeGroup.EMPTY) {};
        var parts = new MultiPartBakedModel(List.of(Pair.of(state -> true, plain)));
        assertTrue(FixedBlockModel.staticParts(parts));
        assertFalse(FixedBlockModel.staticParts(new MultiPartBakedModel(List.of(
                Pair.of(state -> true, plain), Pair.of(state -> {throw new AssertionError();}, dynamic)))));
        assertFalse(FixedBlockModel.staticParts(new MultiPartBakedModel(List.of(
                Pair.of(state -> false, dynamic), Pair.of(state -> true, plain)))));
        assertFalse(FixedBlockModel.staticParts(new MultiPartBakedModel(List.of(Pair.of(state -> true, plain))) {}));
    }

    @Test void selectsTheSameVariantAsASeparateSeededQueryForEachFace() {
        Random random = new Random(792);
        for (int[] weights : new int[][]{{1},{1,1,1,1},{2,1,5,7},{123,456,7},{3,4,123456789}}) {
            var entries=new ArrayList<WeightedEntry.Wrapper<Integer>>();
            for (int i=0;i<weights.length;i++) entries.add(WeightedEntry.wrap(i,weights[i]));
            int total=Arrays.stream(weights).sum();
            for (int n=0;n<8192;n++) {
                long value=switch(n) {
                    case 0 -> Integer.MIN_VALUE;
                    case 1 -> Integer.MAX_VALUE;
                    case 2 -> 0;
                    case 3 -> 0x7fffffff80000000L;
                    default -> random.nextLong();
                };
                int selected=WeightedRandom.getWeightedItem(entries,Math.abs((int)value)%total)
                        .map(WeightedEntry.Wrapper::data).orElse(-1);
                assertEquals(selected,FixedModelSet.index(weights,total,value));
            }
        }
    }
}

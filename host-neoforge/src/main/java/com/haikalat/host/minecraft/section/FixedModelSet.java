package com.haikalat.host.minecraft.section;

import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.MultiPartBakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.client.resources.model.WeightedBakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;

/** A weighted block selects the same child for the layer set and each face, since every
 * query starts with the same position seed. The first child supplies the wrapper's AO policy. */
final class FixedModelSet {
    private final FixedBlockModel[] variants;
    private final int[] weights;
    private final int available, total;

    private FixedModelSet(FixedBlockModel[] variants,int[] weights,int total) {
        this.variants=variants;
        this.weights=weights;
        int mask=0;
        for (var model:variants) mask|=model.available();
        this.available=mask;
        this.total=total;
    }

    static FixedModelSet bake(BlockState state,BakedModel model,RandomSource random,Direction[] sides,int budget) {
        if (model.getClass()==SimpleBakedModel.class) {
            var fixed=new FixedBlockModel(state,(SimpleBakedModel)model,model,random,sides);
            return new FixedModelSet(new FixedBlockModel[]{fixed},null,0);
        }
        if (model instanceof MultiPartBakedModel parts) {
            var fixed=FixedBlockModel.multipart(state,parts,random,sides);
            return fixed==null ? null : new FixedModelSet(new FixedBlockModel[]{fixed},null,0);
        }
        if (model.getClass()!=WeightedBakedModel.class) return null;
        var entries=((WeightedBakedModel)model).list;
        if (entries.isEmpty() || entries.size()>Math.min(128,budget)) return null;
        int total=0;
        for (var entry:entries) {
            if (entry.data().getClass()!=SimpleBakedModel.class) return null;
            total+=entry.getWeight().asInt();
        }
        if (total<=0) return null;
        var variants=new FixedBlockModel[entries.size()];
        int[] weights=new int[variants.length];
        for (int i=0;i<variants.length;i++) {
            var entry=entries.get(i);
            weights[i]=entry.getWeight().asInt();
            variants[i]=new FixedBlockModel(state,(SimpleBakedModel)entry.data(),model,random,sides);
        }
        return new FixedModelSet(variants,weights,total);
    }

    int size() { return variants.length; }

    boolean local() {
        for (var variant:variants) if (!variant.local()) return false;
        return true;
    }

    boolean intersects(int candidates) { return (available & (candidates | 64)) != 0; }

    FixedBlockModel select(BlockState state,BlockPos pos,RandomSource random) {
        if (weights==null) return variants[0];
        random.setSeed(state.getSeed(pos));
        int selected=index(weights,total,random.nextLong());
        return selected<0 ? null : variants[selected];
    }

    static int index(int[] weights,int total,long value) {
        // Preserve the game's low 32-bit cast and abs(MIN_VALUE) behavior.
        int ticket=Math.abs((int)value)%total;
        for (int i=0;i<weights.length;i++) {
            ticket-=weights[i];
            if (ticket<0) return i;
        }
        return -1;
    }
}

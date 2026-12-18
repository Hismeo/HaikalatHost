package com.haikalat.host.minecraft.particle;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import com.haikalat.host.minecraft.scene.PackedLight;
import net.minecraft.world.level.block.Blocks;
import java.util.Arrays;

/** Cache only plain air samples within an uninterrupted particle batch. */
final class ParticleLight {
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private final int[] x = new int[256], y = new int[256], z = new int[256];
    private final int[] light = new int[256], stamps = new int[256];
    private int batch;

    void invalidate() {
        if (++batch==0) {
            Arrays.fill(stamps,0);
            batch=1;
        }
    }

    int sample(ClientLevel level,double px,double py,double pz) {
        pos.set(px,py,pz);
        int bx=pos.getX(), by=pos.getY(), bz=pos.getZ();
        int i=(bx*37 + by*83 + bz) & 255;
        if (stamps[i]==batch && x[i]==bx && y[i]==by && z[i]==bz) return light[i];
        if (!level.hasChunkAt(pos)) return 0;
        var state=level.getBlockState(pos);
        boolean air=state.is(Blocks.AIR) || state.is(Blocks.CAVE_AIR) || state.is(Blocks.VOID_AIR);
        BlockPos at=air ? pos : pos.immutable();
        int packed=PackedLight.read(level,state,at);
        if (air) {
            stamps[i]=batch;
            x[i]=bx;
            y[i]=by;
            z[i]=bz;
            light[i]=packed;
        }
        return packed;
    }
}

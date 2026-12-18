package com.haikalat.host.minecraft.scene;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;

/** The live view may change between two callbacks. Only the caller can decide
 * whether a sampled position is safe to keep for a short uninterrupted batch. */
public final class PackedLight {
    public static int read(ClientLevel level,BlockPos pos) {
        return read(level,level.getBlockState(pos),pos);
    }

    public static int read(ClientLevel level,BlockState state,BlockPos pos) {
        if (state.emissiveRendering(level,pos)) return 0xf000f0;
        int sky=level.getBrightness(LightLayer.SKY,pos);
        int block=level.getBrightness(LightLayer.BLOCK,pos);
        return sky<<20 | Math.max(block,state.getLightEmission(level,pos))<<4;
    }

    private PackedLight() {}
}

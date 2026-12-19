package com.haikalat.host.minecraft.section;

import com.haikalat.host.renderer.api.input.BorderInput;
import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.world.level.biome.BiomeSpecialEffects.GrassColorModifier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.common.world.AuxiliaryLightManager;
import java.util.IdentityHashMap;

/** Single-worker view. ModelData, palettes, biome lookup and light volumes are published together. */
final class Region implements BlockAndTintGetter, LightChunkGetter, AuxiliaryLightManager {
    record Part(FrozenBlocks states, PalettedContainerRO<Holder<Biome>> biomes,
                DataLayer block, DataLayer sky, boolean flatSky, Long2IntOpenHashMap auxiliary,
                Long2ObjectMap<ModelData> models) {}

    private final Part[] parts;
    final int missing;
    private int dependencies;
    private BlockState[] cells;
    private final int x0, y0, z0, minY, height, radius, defaultSky;
    private final BiomeManager biomes;
    private final float[] shade;
    private final Long2ObjectFunction<ModelData> models;
    /** A worker owns this for exactly one active snapshot. Consecutive four-block
     * cells share corners. Each of the 10 x 10 x 6 candidates is read at most once. */
    static final class Tints {
        final TintGrid[] grids=new TintGrid[3];
        final IdentityHashMap<ColorResolver,Blend> colors=new IdentityHashMap<>(4);
        final Biome[] uniform=new Biome[9*9*5];
        final int[] examined=new int[uniform.length];
        final Biome[] corners=new Biome[10*10*6];
        final int[] loaded=new int[corners.length];
        final BlockPos.MutableBlockPos pos=new BlockPos.MutableBlockPos();
        int generation;

        void begin() {
            if (++generation==0) {
                java.util.Arrays.fill(examined,0);
                java.util.Arrays.fill(loaded,0);
                generation=1;
            }
        }
    }
    private Tints tints;
    private LevelLightEngine light;

    Region(int x, int y, int z, Part[] parts, int minY, int height, int radius, boolean worldSky,
           BiomeManager source, float[] shade, Long2ObjectFunction<ModelData> models) {
        x0=x-1; y0=y-1; z0=z-1;
        this.parts=parts;
        int mask=0;
        for (int i=0;i<9;i++) if (i!=4 && parts[9+i]==null) mask |= 1<<i;
        missing=mask;
        this.minY=minY;
        this.height=height;
        this.radius=radius;
        this.defaultSky=worldSky ? 15 : 0;
        this.shade=shade;
        this.models=models;
        biomes=source.withDifferentSource(this::biome);
    }

    Part part(int sx, int sy, int sz) {
        int x = sx-x0, y = sy-y0, z = sz-z0;
        if ((x|y|z) < 0 || x > 2 || y > 2 || z > 2) return null;
        return parts[x + z*3 + y*9];
    }

    int takeDependencies() {
        int result=dependencies;
        dependencies=0;
        return result;
    }

    // Model callbacks may probe beyond the one-cell geometry halo.
    private void observe(BlockPos pos) {
        int dx=(pos.getX()>>4)-x0-1, dz=(pos.getZ()>>4)-z0-1;
        if (Math.abs(dx)<=1 && Math.abs(dz)<=1) dependencies |= BorderInput.column(dx,dz) & missing;
    }

    private Part part(BlockPos pos) {
        if (missing!=0) observe(pos);
        return part(pos.getX()>>4,pos.getY()>>4,pos.getZ()>>4);
    }

    /** The section, face neighbours and AO diagonal probes share one worker-local decode. */
    BlockState stateAt(int cell) {
        BlockState state = cells[cell];
        if (state != null) return state;
        int address = CellAddress.source(cell);
        Part p = parts[address >>> 12];
        return cells[cell] = p == null || p.states == null ? Blocks.AIR.defaultBlockState()
                : p.states.get(address & 4095);
    }

    @Override public BlockState getBlockState(BlockPos pos) {
        int cell = CellAddress.cell(pos.getX()-((x0+1)<<4), pos.getY()-((y0+1)<<4), pos.getZ()-((z0+1)<<4));
        if (cell >= 0 && cells != null) {
            if (missing!=0) observe(pos);
            return stateAt(cell);
        }
        // Mod model callbacks may look beyond the one-block AO halo.
        Part p = part(pos);
        if (p == null || p.states == null) return Blocks.AIR.defaultBlockState();
        return p.states.get((pos.getX() & 15) | (pos.getZ() & 15) << 4 | (pos.getY() & 15) << 8);
    }

    @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
    @Override public ModelData getModelData(BlockPos pos) {
        if (models!=null) {
            if (missing!=0) observe(pos);
            return models.get(pos.asLong());
        }
        var part=part(pos);
        return part==null || part.models==null ? ModelData.EMPTY : part.models.getOrDefault(pos.asLong(),ModelData.EMPTY);
    }
    // Block entities stay on their owning thread. Static model inputs come through the published ModelData.
    @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
    @Override public float getShade(Direction dir, boolean shaded) { return shade[shaded ? dir.ordinal() : 6]; }
    @Override public int getHeight() { return height; }
    @Override public int getMinBuildHeight() { return minY; }
    @Override public BlockGetter getLevel() { return this; }
    @Override public LightChunk getChunkForLighting(int x, int z) { return null; }
    @Override public LevelLightEngine getLightEngine() {
        if (light == null) light = new RegionLight(this);
        return light;
    }

    /** Resolve the immutable block and sky layers together for one AO sample. */
    int packedLight(int cell,int emission) {
        int address = CellAddress.source(cell);
        Part p = parts[address >>> 12];
        if (p == null) return Math.max(0,emission)<<4 | defaultSky<<20;
        return LightSnapshots.packed(p.block,p.sky,p.flatSky,defaultSky,address,emission);
    }

    @Override public int getBrightness(LightLayer layer, BlockPos pos) {
        Part p = part(pos);
        boolean sky = layer == LightLayer.SKY;
        DataLayer data = p == null ? null : sky ? p.sky : p.block;
        if (data == null) return sky ? defaultSky : 0;
        return data.get(pos.getX()&15,sky && p.flatSky ? 0 : pos.getY()&15,pos.getZ()&15);
    }

    @Override public AuxiliaryLightManager getAuxLightManager(ChunkPos pos) { return this; }
    @Override public int getLightAt(BlockPos pos) {
        Part p = part(pos);
        return p == null || p.auxiliary == null ? 0 : p.auxiliary.get(pos.asLong());
    }
    @Override public void setLightAt(BlockPos pos, int value) { throw new UnsupportedOperationException("Read-only snapshot"); }

    private Holder<Biome> biome(int x, int y, int z) {
        y = Math.clamp(y,minY>>2,((minY+height)>>2)-1);
        Part p = part(x>>2,y>>2,z>>2);
        return (p == null || p.biomes == null ? parts[13] : p).biomes.get(x&3,y&3,z&3);
    }

    FrozenBlocks begin(BlockState[] state, Tints scratch) {
        cells = state;
        java.util.Arrays.fill(state, null);
        tints = scratch;
        tints.begin();
        return parts[13]==null ? null : parts[13].states;
    }

    void end() {
        cells = null;
        if (tints!=null) tints.colors.clear();
        tints = null;
    }

    @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        // Biome zoom can sample two blocks beyond the blend square, even on a cache hit.
        if (missing!=0) dependencies |= missing & BorderInput.footprint(
                pos.getX()-((x0+1)<<4),pos.getZ()-((z0+1)<<4),radius+2);
        var colors=tints.colors;
        var blend=colors.get(resolver);
        if (blend==null) {
            int slot=colors.size();
            var reuse=tints.grids;
            TintGrid grid;
            if (slot<reuse.length) {
                if (reuse[slot]==null) reuse[slot]=new TintGrid();
                grid=reuse[slot];
            } else grid=new TintGrid();
            grid.begin((x0+1)*16,(y0+1)*16,(z0+1)*16,radius);
            blend=new Blend(resolver,grid);
            colors.put(resolver,blend);
        }
        return blend.grid.get(pos.getX(),pos.getY(),pos.getZ(),blend);
    }

    private final class Blend implements TintGrid.Source {
        final ColorResolver resolver;
        final TintGrid grid;
        private final boolean grass, foliage;
        private Biome cached;
        private int lastColor;

        Blend(ColorResolver resolver,TintGrid grid) {
            this.resolver=resolver;
            this.grid=grid;
            grass=resolver==BiomeColors.GRASS_COLOR_RESOLVER;
            foliage=resolver==BiomeColors.FOLIAGE_COLOR_RESOLVER;
        }

        @Override public int color(int x,int y,int z) {
            Biome biome=tintBiome(x,y,z);
            if (biome==cached) return lastColor;
            int color=resolver.getColor(biome,x,z);
            // Only these built-in paths are constant in X/Z. Swamp grass, extension
            // modifiers and third-party resolvers must keep receiving their coordinates.
            if (foliage || grass && uniformGrass(biome.getSpecialEffects().getGrassColorModifier())) {
                cached=biome;
                lastColor=color;
            }
            return color;
        }
    }

    private static boolean uniformGrass(GrassColorModifier modifier) {
        return modifier==GrassColorModifier.NONE || modifier==GrassColorModifier.DARK_FOREST;
    }

    private Biome tintBiome(int x,int y,int z) {
        // The biome zoom chooses one of the eight corners surrounding (position - 2) / 4.
        // Only skip its distance calculation when all eight choices are the same biome.
        int qx=(x-2)>>2, qy=(y-2)>>2, qz=(z-2)>>2;
        int ix=qx-(x0+1)*4+3, iy=qy-(y0+1)*4+1, iz=qz-(z0+1)*4+3;
        if ((ix|iy|iz)>=0 && ix<9 && iz<9 && iy<5) {
            int index=(iy*9+iz)*9+ix;
            if (tints.examined[index]!=tints.generation) {
                tints.uniform[index]=commonBiome(qx,qy,qz,(iy*10+iz)*10+ix);
                tints.examined[index]=tints.generation;
            }
            if (tints.uniform[index]!=null) return tints.uniform[index];
        }
        return biomes.getBiome(tints.pos.set(x,y,z)).value();
    }

    private Biome commonBiome(int x,int y,int z,int base) {
        Biome first=null;
        for (int i=0;i<8;i++) {
            int dx=i&1, dz=(i>>1)&1, dy=i>>2;
            int index=base+dx+10*dz+100*dy;
            if (tints.loaded[index]!=tints.generation) {
                tints.corners[index]=biome(x+dx,y+dy,z+dz).value();
                tints.loaded[index]=tints.generation;
            }
            if (i==0) first=tints.corners[index];
            else if (tints.corners[index]!=first) return null;
        }
        return first;
    }
}

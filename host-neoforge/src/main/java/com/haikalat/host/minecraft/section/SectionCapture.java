package com.haikalat.host.minecraft.section;

import com.haikalat.host.minecraft.neoforge.model.ExtraGeometry;
import com.haikalat.host.renderer.api.input.BorderInput;
import com.haikalat.host.renderer.api.input.EditInput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.neoforged.neoforge.client.model.data.ModelDataManager;
import net.neoforged.neoforge.client.model.data.ModelData;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/** Copy just the 3x3x3 neighborhood used by admitted jobs. Overlap is shared within one admission round. */
public final class SectionCapture implements BorderInput {
    private static final Direction[] DIRECTIONS = Direction.values();
    private final CaptureColumns columns;
    private final ExtraGeometry.Capture geometry;
    private final ExtraGeometry.AirDispatch airEvents;
    private final ModelDataManager modelData;
    private final boolean sectionData;
    private final int bottom, height;
    private final boolean hasSky;
    private boolean capturing;
    private final FrozenBlocks.Cache blocks = new FrozenBlocks.Cache();
    private final LightSnapshots snapshots = new LightSnapshots();
    private EditInput.Generation resourceGeneration = new EditInput.Generation();
    private java.util.Set<BlockState> localModels=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Region.Part AIR=new Region.Part(null,null,null,null,false,null,null);
    private final Minecraft game;
    private final ClientLevel level;
    private ClientChunkCache.Storage storage;
    private ColumnWindow window;
    private float[] shade;
    private int blend;
    private boolean ambient;

    public SectionCapture(Minecraft game, ClientLevel level,ExtraGeometry.AirDispatch airEvents) {
        this.game=game;
        this.level=level;
        this.airEvents=airEvents;
        columns = new CaptureColumns(level.getChunkSource());
        geometry = new ExtraGeometry.Capture(level);
        modelData = level.getModelDataManager();
        sectionData = modelData.getClass() == ModelDataManager.class;
        bottom = level.getMinSection();
        height = level.getSectionsCount();
        hasSky = level.dimensionType().hasSkyLight();
    }

    private LevelChunk column(int x, int z) {
        return capturing ? columns.get(x,z).chunk : level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false);
    }

    @Override public ColumnWindow columnWindow() {
        var source = level.getChunkSource();
        if (level.getClass()!=ClientLevel.class || source.getClass()!=ClientChunkCache.class) return null;
        var current = source.storage;
        int x = current.viewCenterX, z = current.viewCenterZ;
        if (current != storage || x != window.x() || z != window.z()) {
            window = new ColumnWindow(x,z,current.chunkRadius, current == storage ? window.storage() : new ColumnWindow.Storage());
            storage = current;
        }
        return window;
    }
    @Override public boolean loaded(int x, int z) { return column(x,z) != null; }
    @Override public long knownAir(int x,int z,int bottom,int count) {
        var chunk=column(x,z);
        if (chunk==null) return 0;
        long mask=0;
        for (int i=0;i<Math.min(64,count);i++) if (chunk.isSectionEmpty(bottom+i)) mask|=1L<<i;
        return mask;
    }

    @Override public boolean openAtCapture(int x,int y,int z,int threshold) {
        var chunk=column(x,z);
        if (chunk==null) return false;
        var part=chunk.getSection(y-bottom);
        // Fluids contribute to the count, so it is an upper bound for solid cells.
        return part.getClass()==LevelChunkSection.class && (Short.toUnsignedInt(part.nonEmptyBlockCount)<threshold
                || !part.maybeHas(state -> state.getClass()!=BlockState.class || state.canOcclude()));
    }

    @Override public boolean finishAir(int x,int y,int z) {
        if (airEvents==null) return false;
        var chunk=column(x,z);
        return chunk!=null && chunk.isSectionEmpty(y) && airEvents.finish(level,x,y,z);
    }
    @Override public boolean lightReady(int x, int y, int z) {
        var lights = level.getLightEngine();
        // 1.21.1 checks the two source-column sets. Custom engines may use Y.
        if (!capturing || lights.getClass() != LevelLightEngine.class) {
            return lights.lightOnInSection(SectionPos.of(x,y,z));
        }
        var column = columns.get(x,z);
        if (column.light == 0) {
            column.light = (byte)(lights.lightOnInSection(SectionPos.of(x,y,z)) ? 1 : -1);
        }
        return column.light > 0;
    }

    @Override public void beginCapture() {
        // Most passes reuse identical shade coefficients. Only publish a replacement
        // when the dimension changes the values, never mutate an array lent to a worker.
        float[] next = shade;
        for (int i=0;i<=DIRECTIONS.length;i++) {
            float value = i == DIRECTIONS.length ? level.getShade(Direction.UP,false) : level.getShade(DIRECTIONS[i],true);
            if (next != null && next[i] == value) continue;
            if (next == shade) next = shade == null ? new float[7] : shade.clone();
            next[i] = value;
        }
        if (shade!=null && shade!=next) {
            resourceGeneration = new EditInput.Generation();
            localModels=java.util.concurrent.ConcurrentHashMap.newKeySet();
        }
        shade = next;
        blend = game.options.biomeBlendRadius().get();
        ambient = Minecraft.useAmbientOcclusion();
        capturing = true;
    }

    @Override public View capture(int x, int y, int z) {
        return capture(x,y,z,false);
    }

    @Override public View captureEdit(int x,int y,int z) {
        return capture(x,y,z,true);
    }

    private View capture(int x,int y,int z,boolean edit) {
        var extra = geometry.capture(SectionPos.of(x,y,z));
        var origin = columns.get(x,z);
        LevelChunk center = origin.chunk;
        if (center == null || (extra == null && center.isSectionEmpty(y))) return null;
        var parts = new Region.Part[27];
        int mask=edit && extra==null && sectionData ? localParts(origin,x,y,z,parts) : CellAddress.ALL;
        if (mask==CellAddress.ALL) for (int dz=-1; dz<=1; dz++) {
            for (int dx=-1; dx<=1; dx++) {
                var column = dx == 0 && dz == 0 ? origin : columns.get(x+dx,z+dz);
                if (column.chunk == null) continue;
                // Capture top-down so lower gaps can reuse the upper section's sky sample.
                for (int dy=1; dy>=-1; dy--) {
                    parts[13+dx+dz*3+dy*9] = part(column,x+dx,y+dy,z+dz);
                }
            }
        }

        // A replacement manager may give its volume snapshot custom semantics.
        var data = sectionData ? null : modelData.snapshotSectionRegion(x-1,y-1,z-1,x+1,y+1,z+1);
        var region = new Region(x,y,z,parts,level.getMinBuildHeight(),level.getHeight(),blend,
                hasSky,level.getBiomeManager(),shade,data);
        var globals = origin.globals(y,game.getBlockEntityRenderDispatcher());
        return new SectionData(x*16,y*16,z*16,region,game.getBlockRenderer().getBlockModelShaper(),
                game.getBlockColors(),ambient,globals,extra,resourceGeneration,localModels,Integer.bitCount(mask));
    }

    private int localParts(CaptureColumns.Column column,int x,int y,int z,Region.Part[] parts) {
        if (localModels.isEmpty() || level.getClass()!=ClientLevel.class
                || level.getChunkSource().getClass()!=ClientChunkCache.class
                || level.getLightEngine().getClass()!=LevelLightEngine.class) return CellAddress.ALL;
        // Preserve the border-repair protocol, including columns missing only diagonally.
        for (int dz=-1;dz<=1;dz++) for (int dx=-1;dx<=1;dx++) {
            var chunk=columns.get(x+dx,z+dz).chunk;
            if (chunk==null || chunk.getClass()!=LevelChunk.class) return CellAddress.ALL;
        }
        if (column.chunk.getSection(y-bottom).getClass()!=LevelChunkSection.class) return CellAddress.ALL;
        var center=part(column,x,y,z);
        if (center.states()==null || !local(center)) return CellAddress.ALL;
        int mask=center.states().footprint();
        if (mask==CellAddress.ALL) return mask;
        // A neighbour can supply an external face-hiding or lighting callback.
        // Prove it local too, or let the full capture reuse the parts already copied.
        parts[13]=center;
        for (int bits=mask ^ CellAddress.CENTER;bits!=0;bits^=Integer.highestOneBit(bits)) {
            int i=31-Integer.numberOfLeadingZeros(bits);
            int sx=x+i%3-1, sy=y+i/9-1, sz=z+i/3%3-1;
            var source=columns.get(sx,sz);
            int index=sy-bottom;
            if (index>=0 && index<height && source.chunk.getSection(index).getClass()!=LevelChunkSection.class)
                return CellAddress.ALL;
            var input=part(source,sx,sy,sz);
            if (!local(input)) return CellAddress.ALL;
            parts[i]=input;
        }
        for (int i=0;i<parts.length;i++) if (parts[i]==null) parts[i]=AIR;
        return mask;
    }

    private boolean local(Region.Part part) {
        return part.models()==null && part.auxiliary()==null
                && (part.states()==null || part.states().local(localModels));
    }

    private Region.Part part(CaptureColumns.Column column,int x,int y,int z) {
        int index=y-bottom+1;
        if (column.parts==null) column.parts=new Region.Part[height+2];
        var part=column.parts[index];
        if (part!=null) return part;
        var above=index+1<column.parts.length ? column.parts[index+1] : null;
        return column.parts[index]=copyPart(column,x,y,z,above);
    }

    private Region.Part copyPart(CaptureColumns.Column column, int x, int y, int z, Region.Part above) {
        var pos = SectionPos.of(x,y,z);
        // getAt refreshes pending data on the owner thread. Its view is live, so
        // only a private copy (or null for an empty section) may reach workers.
        Long2ObjectOpenHashMap<ModelData> models=null;
        if (sectionData) {
            var live=modelData.getAt(pos);
            if (!live.isEmpty()) models=new Long2ObjectOpenHashMap<>(live);
        }
        var lights = level.getLightEngine();
        var block = lights.getLayerListener(LightLayer.BLOCK).getDataLayerData(pos);
        var skyLight = lights.getLayerListener(LightLayer.SKY);
        var sky = skyLight.getDataLayerData(pos);
        boolean flat = sky == null;
        if (flat && hasSky) {
            sky=snapshots.inheritedSky(above,skyLight,pos,level.getMaxSection());
        } else sky=snapshots.copy(sky);
        int index = y - bottom;
        var section = index >= 0 && index < height ? column.chunk.getSection(index) : null;
        // The client replaces a biome container as a unit. Palettes and mutable light data must be copied.
        return new Region.Part(section == null || section.hasOnlyAir() ? null : blocks.capture(section.getStates(),x,y,z),
                section == null ? null : section.getBiomes(),snapshots.copy(block),sky,flat,column.auxiliary(),models);
    }

    @Override public void invalidateColumn(int x,int z) {
        columns.invalidate(x,z);
        geometry.clear();
    }

    @Override public void endCapture() {
        capturing = false;
        columns.finish();
        geometry.clear();
    }
}

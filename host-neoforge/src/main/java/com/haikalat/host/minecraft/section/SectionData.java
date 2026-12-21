package com.haikalat.host.minecraft.section;

import com.haikalat.host.minecraft.blaze3d.LayerConsumer;
import com.haikalat.host.minecraft.blaze3d.Layers;
import com.haikalat.host.minecraft.model.Assets;
import com.haikalat.host.minecraft.neoforge.model.ExtraGeometry;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.BorderInput;
import com.haikalat.host.renderer.api.input.EditInput;
import com.haikalat.host.renderer.api.input.SectionInput.*;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.SingleThreadedRandomSource;
import net.minecraft.world.phys.shapes.Shapes;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.client.textures.FluidSpriteCache;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.RandomAccess;

/** A lazily decoded neighborhood. All per-cell caches are reused by the worker. */
final class SectionData implements BorderInput.View, EditInput {
    // The 21.1.215 model renderer repeats the first edge, 21.1.267 uses the matching edge.
    private static final boolean FIRST_EDGE = "21.1.215".equals(
            net.neoforged.fml.loading.FMLLoader.versionInfo().neoForgeVersion());
    @Override public boolean firstEdgeFallback() { return FIRST_EDGE; }
    private static final Direction[] DIRECTIONS = {Direction.WEST,Direction.EAST,Direction.NORTH,Direction.SOUTH,Direction.DOWN,Direction.UP};
    private static final Face[] NORMALS = Face.values();
    private static final int LIGHT_CHECKED = 1 << 8;
    private static final ThreadLocal<Scratch> LOCAL = ThreadLocal.withInitial(Scratch::new);

    /** Cached only as long as the owning resource generation. Neither position nor
     * biome tint, emitted light or the result of a world-dependent predicate lives here. */
    private static final class Traits {
        final boolean staticShape;
        int flags = -1;
        FixedModelSet fixed;
        int editMaterial;

        Traits(BlockState state) {
            staticShape = state.getClass() == BlockState.class && !state.getBlock().hasDynamicShape();
        }

        void model(FixedModelSet set) {
            fixed = set;
            if (flags >= 0 && !set.intersects(0)) flags |= Cell.DIRECTIONAL;
        }
    }

    private static final class Scratch {
        final int[] flags = new int[Cell.COUNT], light = new int[Cell.COUNT];
        final float[] ambient = new float[Cell.COUNT];
        final byte[] sampled = new byte[Cell.COUNT];
        final int[] byChoice = new int[256];
        final BlockState[] state = new BlockState[Cell.COUNT];
        final TextureAtlasSprite[] fluidImages = new TextureAtlasSprite[3];
        final Sprite[] sprites = new Sprite[3];
        final Region.Tints tints = new Region.Tints();
        final SingleThreadedRandomSource random = new SingleThreadedRandomSource(0);
        final BlockPos.MutableBlockPos cell = new BlockPos.MutableBlockPos(), other = new BlockPos.MutableBlockPos();
        final FaceVisibility occlusion = new FaceVisibility();
        final BlockPos.MutableBlockPos modelPos = new BlockPos.MutableBlockPos();
        final IdentityHashMap<BlockState,Traits> known = new IdentityHashMap<>();
        BlockState last;
        Traits previous;

        Traits traits(BlockState state) {
            if (state == last) return previous;
            var traits = known.get(state);
            if (traits == null) {
                if (known.size() >= 8192) return null;
                known.put(state, traits = new Traits(state));
            }
            last = state;
            return previous = traits;
        }

        void decode(FrozenBlocks source) {
            if (source==null) return;
            // Reuse only results of prior real lookups. Unused palette entries must
            // never run a block or model callback just because they remain registered.
            for (int i=0;i<source.choices();i++) {
                BlockState value=source.choice(i);
                if (value==Blocks.AIR.defaultBlockState() || value==Blocks.CAVE_AIR.defaultBlockState()
                        || value==Blocks.VOID_AIR.defaultBlockState()) byChoice[i]=Cell.AIR;
                else {
                    var traits=known.get(value);
                    byChoice[i]=traits==null ? -1 : traits.flags;
                }
            }
            source.decode(state,flags,byChoice);
        }

        Sprite sprite(TextureAtlasSprite image, int slot) {
            if (fluidImages[slot] != image) {
                sprites[slot] = Assets.sprite(image,0);
                fluidImages[slot] = image;
            }
            return sprites[slot];
        }

        int variants;
        Object generation;
        void reset(Object resources) {
            if (generation!=resources) {
                known.clear();
                last = null;
                previous = null;
                occlusion.reset();
                Arrays.fill(fluidImages,null);
                Arrays.fill(sprites,null);
                variants=0;
                generation=resources;
            }
            Arrays.fill(flags,-1);
            Arrays.fill(sampled,(byte)0);
        }
    }

    private final Region world;
    private final int x0,y0,z0;
    private final BlockModelShaper models;
    private final BlockColors colors;
    private final boolean ao;
    private final LongOpenHashSet globals;
    private final ExtraGeometry geometry;
    private final EditInput.Generation generation;
    private final java.util.Set<BlockState> localModels;
    private final int capturedParts;
    private Scratch cache;
    private LayerConsumer fluids;
    private net.minecraft.world.level.material.Fluid currentFluid;

    SectionData(int x, int y, int z, Region world, BlockModelShaper models, BlockColors colors,
                boolean ao, LongOpenHashSet globals, ExtraGeometry extras,EditInput.Generation generation,
                java.util.Set<BlockState> localModels, int capturedParts) {
        x0=x; y0=y; z0=z;
        this.world=world;
        this.models=models;
        this.colors=colors;
        this.ao=ao;
        this.globals=globals;
        geometry=extras;
        this.generation=generation;
        this.localModels=localModels;
        this.capturedParts=capturedParts;
    }

    private BlockPos.MutableBlockPos position(int i) {
        return cache.cell.set(x0+Cell.x(i),y0+Cell.y(i),z0+Cell.z(i));
    }

    @Override public void afterBuild() {
        world.end();
        cache = null;
        fluids = null;
        currentFluid = null;
    }

    @Override public int missingColumns() { return world.missing; }
    @Override public EditInput.Generation editGeneration() { return geometry==null ? generation : null; }
    @Override public boolean editAmbient() { return ao; }
    @Override public boolean interiorOnly() { return capturedParts==1; }
    @Override public int capturedParts() { return capturedParts; }

    // Only previously evaluated, untinted vanilla models can skip emission. Never
    // load a model, probe mod callbacks, or cache a position-dependent material.
    @Override public int editSample(int cell) {
        BlockState state=world.stateAt(cell);
        int material;
        if (state==Blocks.AIR.defaultBlockState()) material=1;
        else if (state==Blocks.CAVE_AIR.defaultBlockState()) material=2;
        else if (state==Blocks.VOID_AIR.defaultBlockState()) material=3;
        else {
            var traits=cache.known.get(state);
            if (traits==null || traits.editMaterial<=0) return -1;
            material=traits.editMaterial;
        }
        // The two light nibbles occupy bits 4..7 and 20..23.
        return (material<<8) | world.packedLight(cell,0);
    }

    @Override public int takeDependencies() { return world.takeDependencies(); }
    @Override public void beginPatch() { begin(false); }

    private void begin(boolean decode) {
        cache=LOCAL.get();
        cache.reset(generation);
        var source=world.begin(cache.state,cache.tints);
        if (decode) cache.decode(source);
    }

    @Override public int[] decodedFlags() {
        if (cache==null) begin(true);
        return cache.flags;
    }

    @Override public int meshFlags(int i) {
        if (cache==null) decodedFlags();
        int f = cache.flags[i];
        if (f >= 0) return f & ~(LIGHT_CHECKED | Cell.BLOCKS_LIGHT);
        var state = world.stateAt(i);
        if (state.isAir() && !state.hasBlockEntity() && state.getFluidState().isEmpty()) return cache.flags[i] = Cell.AIR;
        var traits = cache.traits(state);
        if (traits != null && traits.flags >= 0) return cache.flags[i] = traits.flags;
        var pos = position(i);
        f = 0;
        if (state.isSolidRender(world,pos)) f |= Cell.SOLID;
        if (state.isCollisionShapeFullBlock(world,pos)) f |= Cell.FULL;
        if (state.getRenderShape() == RenderShape.MODEL) f |= Cell.MODEL;
        if (!state.getFluidState().isEmpty()) f |= Cell.FLUID;
        if (state.hasBlockEntity()) f |= Cell.BLOCK_ENTITY;
        if (traits != null && traits.staticShape) traits.flags = f;
        return cache.flags[i] = f;
    }

    @Override public int flags(int i) {
        int flags = cache == null || cache.flags[i] < 0 ? meshFlags(i) : cache.flags[i];
        if ((flags & (Cell.AIR | LIGHT_CHECKED)) == 0) {
            var state = cache.state[i];
            var pos = position(i);
            if (state.isViewBlocking(world,pos) && state.getLightBlock(world,pos)>0) flags |= Cell.BLOCKS_LIGHT;
            cache.flags[i] = flags | LIGHT_CHECKED;
        }
        return flags & ~LIGHT_CHECKED;
    }

    @Override public boolean globalEntity(int i) { return globals != null && globals.contains(position(i).asLong()); }
    @Override public float shade(Face face) { return world.getShade(DIRECTIONS[face.ordinal()],true); }

    @Override public int light(int i) {
        if ((cache.sampled[i]&1)==0) {
            cache.light[i]=flatLight(i,i);
            cache.sampled[i]|=1;
        }
        return cache.light[i];
    }

    @Override public int flatLight(int rendered, int sample) {
        var pos = position(sample);
        var state = world.stateAt(rendered);
        if (state.emissiveRendering(world,pos)) return 0xf000f0;
        return world.packedLight(sample,state.getLightEmission(world,pos));
    }

    @Override public float ambient(int i) {
        if ((cache.sampled[i]&2)==0) {
            cache.ambient[i]=world.stateAt(i).getShadeBrightness(world,position(i));
            cache.sampled[i]|=2;
        }
        return cache.ambient[i];
    }

    @Override public void quads(int i, int candidates, ModelSink output) {
        var state = cache.state[i];
        var traits=cache.traits(state);
        FixedModelSet fixed=traits==null ? null : traits.fixed;
        if (fixed!=null) {
            emit(fixed,state,i,candidates,output);
            return;
        }
        var model = models.getBlockModel(state);
        var random = cache.random;
        if (traits!=null && cache.variants<4096 &&
                (fixed=FixedModelSet.bake(state,model,random,DIRECTIONS,4096-cache.variants))!=null) {
            cache.variants+=fixed.size();
            traits.model(fixed);
            if (traits.staticShape) {
                traits.editMaterial=EditMaterials.id(state,fixed);
                if (traits.editMaterial>0) localModels.add(state);
            }
            emit(fixed,state,i,candidates,output);
            return;
        }
        // A model callback may query neighbour lighting and move cache.cell.
        var pos = position(i).immutable();
        long seed = state.getSeed(pos);
        random.setSeed(seed);
        var data = model.getModelData(world,pos,state,world.getModelData(pos));
        var offset = state.getOffset(world,pos);
        var types = model.getRenderTypes(state,random,data);
        for (var type : types) {
            var layer = Layers.of(type);
            boolean smooth = ao && switch (model.useAmbientOcclusion(state,data,type)) {
                case DEFAULT -> state.getLightEmission(world,pos) == 0;
                case TRUE -> true;
                case FALSE -> false;
            };
            for (int face=0; face<=6; face++) {
                if (face!=6 && (candidates & (1<<face))==0) continue;
                Direction dir = face == 6 ? null : DIRECTIONS[face];
                random.setSeed(seed);
                var quads = model.getQuads(state,dir,random,data,type);
                if (quads.isEmpty()) continue;
                if (dir != null && !cache.occlusion.visible(world,state,pos,dir,i+NORMALS[face].step)) continue;
                // Composite models can return a view that scans child lists for both
                // size() and get(). Avoid allocating iterators for tiny or indexed lists.
                int count = quads.size();
                var cursor = count > 8 && !(quads instanceof RandomAccess) ? quads.iterator() : null;
                for (int q=0; q<count; q++) {
                    var quad = cursor == null ? quads.get(q) : cursor.next();
                    int tint = quad.isTinted() ? Assets.rgba(colors.getColor(state,world,pos,quad.getTintIndex()) | 0xff000000) : -1;
                    var normal = quad.getDirection();
                    output.quad(layer,Assets.face(normal),quad.getVertices(),tint,world.getShade(normal,quad.isShade()),
                            smooth && quad.hasAmbientOcclusion(),(float)offset.x,(float)offset.y,(float)offset.z,
                            dir==null ? null : NORMALS[face]);
                }
            }
        }
    }

    private void emit(FixedModelSet fixed,BlockState state,int i,int candidates,ModelSink output) {
        if (!fixed.intersects(candidates)) return;
        // Lighting callbacks move cache.cell. The model's borrowed position must be independent.
        var pos=cache.modelPos.set(x0+Cell.x(i),y0+Cell.y(i),z0+Cell.z(i));
        var chosen=fixed.select(state,pos,cache.random);
        if (chosen!=null) chosen.emit(state,world,colors,pos,i,cache.occlusion,ao,candidates,output);
    }

    @Override public float fluidHeight(int cell, int id) {
        var state = world.stateAt(cell);
        var fluid = state.getFluidState();
        if (!currentFluid.isSame(fluid.getType())) return state.isSolid() ? -1 : 0;
        return currentFluid.isSame(world.stateAt(cell+Cell.STEP_Y).getFluidState().getType())
                ? 1 : fluid.getOwnHeight();
    }

    @Override public Fluid fluid(int cell, VertexSink special) {
        var state = cache.state[cell];
        var pos = position(cell);
        var fluid = state.getFluidState();
        var type = ItemBlockRenderTypes.getRenderLayer(fluid);
        var client = IClientFluidTypeExtensions.of(fluid);
        if (fluids == null) fluids = new LayerConsumer(special);
        if (client.renderFluid(fluid,world,pos,fluids.layer(type),state)) {
            fluids.finish();
            return null;
        }
        int visible=0, overlay=0;
        for (int j=0; j<6; j++) {
            Direction dir = DIRECTIONS[j];
            var neighbor = cache.other.setWithOffset(pos,dir);
            var other = world.stateAt(cell+NORMALS[j].step);
            if (other.shouldHideAdjacentFluidFace(dir.getOpposite(),fluid)) continue;
            if (dir != Direction.UP && state.canOcclude()
                    && Shapes.blockOccudes(Shapes.block(),state.getOcclusionShape(world,pos),dir.getOpposite())) continue;
            if (dir != Direction.UP && other.isSolidRender(world,neighbor)) continue;
            visible |= 1<<j;
            if (j<4 && other.shouldDisplayFluidOverlay(world,neighbor,fluid)) overlay |= 1<<j;
        }
        if (visible == 0) return null;
        var sprites = FluidSpriteCache.getFluidSprites(world,pos,fluid);
        var flow = fluid.getFlow(world,pos);
        currentFluid = fluid.getType();
        return new Fluid(0,Layers.of(type),Assets.rgba(client.getTintColor(fluid,world,pos)),visible,overlay,
                cache.sprite(sprites[0],0),cache.sprite(sprites[1],1),cache.sprite(sprites[2],2),
                sprites[0].uvShrinkRatio(),(float)flow.x,(float)flow.z,fluid.shouldRenderBackwardUpFace(world,pos.above()));
    }

    @Override public void extras(VertexSink sink) { if (geometry != null) geometry.append(sink); }
}

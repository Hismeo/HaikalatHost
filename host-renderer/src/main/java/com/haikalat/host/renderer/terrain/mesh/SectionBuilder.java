package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.terrain.visibility.flood.SectionFlood;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import static java.lang.Float.floatToRawIntBits;
import static java.lang.Float.intBitsToFloat;

/** Worker-local scratch. No worker ever touches the section table or any GPU resource. */
public final class SectionBuilder implements SectionInput.ModelSink, SectionInput.VertexSink {
    private final SectionRows rows = new SectionRows();
    private final int[][] words = new int[Layer.COUNT][1024];
    private final int[] used = new int[Layer.COUNT];
    private final int[] preferred = new int[Layer.COUNT];
    private final SectionFlood flood = new SectionFlood();
    private final Lighting lighting = new Lighting();
    private final FluidMesh fluid = new FluidMesh();
    private final LongArrayList local = new LongArrayList(), global = new LongArrayList();
    private final boolean compact, computeBounds;
    private final MeshExchange exchange;
    private SectionInput.Snapshot data;
    private int cell, x, y, z;

    public SectionBuilder() { this(false, false); }

    public SectionBuilder(boolean compact, boolean computeBounds) {
        this(compact,computeBounds,null);
    }

    public SectionBuilder(boolean compact, boolean computeBounds, MeshExchange exchange) {
        this.exchange=exchange;
        this.compact=compact;
        this.computeBounds=computeBounds;
    }

    public SectionMesh build(SectionInput.Snapshot snapshot, int sx, int sy, int sz, BooleanSupplier cancelled) {
        Arrays.fill(used, 0);
        lighting.reset();
        local.clear();
        global.clear();
        data = snapshot;
        try {
            int count = rows.scan(data, cancelled);
            if (count < 0) return null;
            for (z = 0; z < 16; z++) {
                if (cancelled.getAsBoolean()) return null;
                for (y = 0; y < 16; y++) {
                    for (int bits = rows.select(data,y,z); bits != 0; bits &= bits - 1) {
                        x = Integer.numberOfTrailingZeros(bits);
                        cell = Cell.index(x,y,z);
                        int flags = rows.flags(y,z,x);
                        if ((flags & Cell.BLOCK_ENTITY) != 0) {
                            (data.globalEntity(cell) ? global : local).add(Cell.block((sx<<4)+x,(sy<<4)+y,(sz<<4)+z));
                        }
                        if ((flags & Cell.FLUID) != 0) {
                            var state = data.fluid(cell, this);
                            if (state != null) fluid.emit(state, data, cell, x, y, z, this);
                        }
                        if ((flags & Cell.MODEL) == 0) continue;
                        // Full collision only affects AO. A model with empty occlusion faces
                        // (including a modded full collision box) still needs the face callback.
                        int faces = (flags & Cell.SOLID) != 0 ? rows.candidates(x) : 63;
                        data.quads(cell, faces, this);
                    }
                }
            }
            data.extras(this);
            long connectivity = count < SectionMesh.FLOOD_THRESHOLD ? SectionMesh.OPEN : count == 4096 ? 0 : flood.resolve(rows.occupied);
            int[][] layers = new int[Layer.COUNT][];
            int size = 0, mask = 0;
            int[] drawCounts = null;
            var bounds = computeBounds ? new SectionMesh.Bounds() : null;
            for (int i = 0; i < layers.length; i++) {
                if (used[i] % (4 * SectionMesh.WORDS) != 0) throw new IllegalStateException("Partial terrain quad");
                if (used[i] == 0) {
                    layers[i] = SectionMesh.NO_VERTICES;
                    continue;
                }
                if (bounds != null) bounds.include(words[i], used[i]);
                int[] packed = compact && i != Layer.TRANSLUCENT.ordinal() ? CompactVertices.pack(words[i], used[i]) : null;
                if (packed != null) {
                    mask |= 1<<i;
                    int vertices = used[i] / SectionMesh.WORDS;
                    if (packed.length > vertices * CompactVertices.WORDS) {
                        if (drawCounts == null) drawCounts = new int[Layer.COUNT];
                        drawCounts[i] = vertices / 4;
                    }
                }
                if (packed == null && exchange != null && exchange.transferable(i,used[i],words[i].length)) {
                    if (drawCounts == null) drawCounts = new int[Layer.COUNT];
                    drawCounts[i] = used[i] / (4 * SectionMesh.WORDS);
                    layers[i] = words[i];
                    // A capacity belongs to the pool. Estimate a miss from the used range
                    // so one large borrowed array cannot pin every subsequent allocation.
                    preferred[i] = Math.max(preferred[i] >>> 1,Integer.highestOneBit(used[i]-1) << 1);
                    words[i] = SectionMesh.NO_VERTICES;
                } else {
                    layers[i] = packed == null ? Arrays.copyOf(words[i], used[i]) : packed;
                }
                size += (packed == null ? used[i] : packed.length) * Integer.BYTES;
                // A single very large mod mesh must not disable exchanges on all later jobs.
                if (words[i].length > 524288 || exchange!=null && exchange.shouldTrim(i,used[i],words[i].length))
                    words[i] = new int[1024];
            }
            return new SectionMesh(layers, connectivity, local.isEmpty() ? SectionMesh.NO_ENTITIES : local.toLongArray(),
                    global.isEmpty() ? SectionMesh.NO_ENTITIES : global.toLongArray(), size, mask, bounds, drawCounts);
        } finally {
            data = null;
            snapshot.afterBuild();
        }
    }

    @Override public void cube(Layer layer,Face normal,int[] raw,int tint,float shade,boolean smooth,
                               Face group,int order) {
        lighting.sample(data,cell,!smooth && group!=null ? group : normal,true,smooth);
        int slot=layer.ordinal();
        int p=reserve(slot,4);
        int[] out=words[slot];
        float r=(tint&255)/255f,g=(tint>>>8&255)/255f,b=(tint>>>16&255)/255f;
        for (int base=0;base<32;base+=8,order>>>=2) {
            int corner=smooth ? order&3 : 0;
            float value=255*(shade*lighting.brightness(corner));
            int color=0xff000000 | (int)(value*r) | (int)(value*g)<<8 | (int)(value*b)<<16;
            write(out,p,x+intBitsToFloat(raw[base]),y+intBitsToFloat(raw[base+1]),z+intBitsToFloat(raw[base+2]),
                    color,raw[base+4],raw[base+5],lighting.light(corner));
            p+=SectionMesh.WORDS;
        }
    }

    @Override public void quad(Layer layer, Face normal, int[] raw, int tint, float shade, boolean smooth,
                               float ox, float oy, float oz, Face group) {
        int axis = normal.x != 0 ? 0 : normal.y != 0 ? 1 : 2;
        float depth = intBitsToFloat(raw[axis]);
        boolean flush = (normal.ordinal() & 1) == 0 ? depth < 0.0001f : depth > .9999f;
        boolean outer = (flush || (data.meshFlags(cell) & Cell.FULL) != 0)
                && depth == intBitsToFloat(raw[axis+8]) && depth == intBitsToFloat(raw[axis+16])
                && depth == intBitsToFloat(raw[axis+24]);
        if (!smooth && group!=null) lighting.sample(data, cell, group, true, false);
        else lighting.sample(data, cell, normal, outer, smooth);
        boolean partial=smooth && lighting.project(normal,raw);
        int slot = layer.ordinal();
        int p = reserve(slot, 4);
        int[] out = words[slot];
        float red = (tint & 255)/255f, green = (tint>>>8 & 255)/255f, blue = (tint>>>16 & 255)/255f;
        for (int base = 0; base < 32; base += 8) {
            float px = intBitsToFloat(raw[base]), py = intBitsToFloat(raw[base+1]), pz = intBitsToFloat(raw[base+2]);
            float u = smooth ? Math.clamp(normal.x == 0 ? px : pz, 0f, 1f) : 0f;
            float v = smooth ? Math.clamp(normal.y == 0 ? py : pz, 0f, 1f) : 0f;
            int baseColor = raw[base+3];
            float luminance = shade * (partial ? lighting.projectedShade(base>>3) : lighting.brightness(u,v));
            int color = baseColor & 0xff000000
                    | (int)((baseColor & 255) * luminance * red)
                    | (int)((baseColor>>>8 & 255) * luminance * green) << 8
                    | (int)((baseColor>>>16 & 255) * luminance * blue) << 16;
            int light = Lighting.max(raw[base+6],partial ? lighting.projectedLight(base>>3) : lighting.light(u,v));
            write(out, p, x+ox+px, y+oy+py, z+oz+pz, color, raw[base+4], raw[base+5], light);
            p += SectionMesh.WORDS;
        }
    }

    @Override public void vertex(Layer layer, float x, float y, float z, int rgba, float u, float v, int light) {
        int i = layer.ordinal();
        int p = reserve(i, 1);
        write(words[i],p,x,y,z,rgba,floatToRawIntBits(u),floatToRawIntBits(v),light);
    }

    private int reserve(int i, int vertices) {
        int p = used[i];
        int end = used[i] = p + vertices * SectionMesh.WORDS;
        int[] dst = words[i];
        if (end > dst.length) {
            if (dst.length==0) words[i]=exchange.acquire(i,preferred[i]);
            else if (exchange!=null && !compact) words[i]=exchange.grow(i,dst,p);
            else words[i]=Arrays.copyOf(dst,dst.length*2);
        }
        return p;
    }

    private static void write(int[] dst,int p,float x,float y,float z,int rgba,int u,int v,int light) {
        dst[p] = floatToRawIntBits(x); dst[p+1] = floatToRawIntBits(y); dst[p+2] = floatToRawIntBits(z);
        dst[p+3] = rgba; dst[p+4] = u; dst[p+5] = v; dst[p+6] = light;
    }
}

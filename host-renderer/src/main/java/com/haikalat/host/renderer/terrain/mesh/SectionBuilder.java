package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.BorderInput;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.EditInput;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.terrain.visibility.flood.SectionFlood;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import static java.lang.Float.floatToRawIntBits;
import static java.lang.Float.intBitsToFloat;

/** Worker-local scratch. No worker ever touches the section table or any GPU resource. */
public final class SectionBuilder implements SectionInput.ModelSink, SectionInput.VertexSink {
    private static final int MAX_RETAINED_WORDS = 524288;
    private final SectionRows rows = new SectionRows();
    // A small border must not displace the full-size buffers borrowed from MeshExchange.
    private final int[][] body = new int[Layer.COUNT][1024], repair = new int[Layer.COUNT][1024];
    private final int[][] edge = new int[Layer.COUNT][];
    private int[][] words;
    private int[] ranges = new int[BorderMesh.STRIDE * 16];
    private final int[] used = new int[Layer.COUNT];
    private final int[] before = new int[Layer.COUNT];
    private final int[] delta = new int[Layer.COUNT];
    private final int[] firstEdit = new int[Layer.COUNT], lastEdit = new int[Layer.COUNT];
    private final it.unimi.dsi.fastutil.ints.IntArrayList waterBefore = new it.unimi.dsi.fastutil.ints.IntArrayList();
    private final int[] preferred = new int[Layer.COUNT];
    private final SectionFlood flood = new SectionFlood();
    private final Lighting lighting = new Lighting();
    private final FluidMesh fluid = new FluidMesh();
    private final LongArrayList local = new LongArrayList(), global = new LongArrayList();
    private final boolean compact, computeBounds;
    private final MeshExchange exchange;
    private SectionInput.Snapshot data;
    private boolean unchanged;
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
        return build(snapshot,sx,sy,sz,cancelled,null,0,null);
    }

    public SectionMesh build(SectionInput.Snapshot snapshot, int sx, int sy, int sz, BooleanSupplier cancelled,
                             BorderMesh previous, int changes, BorderMesh next) {
        return build(snapshot,sx,sy,sz,cancelled,previous,changes,next,null);
    }

    public SectionMesh build(SectionInput.Snapshot snapshot, int sx, int sy, int sz, BooleanSupplier cancelled,
                             BorderMesh previous, int changes, BorderMesh next, EditRows edits) {
        Arrays.fill(used, 0);
        lighting.reset();
        local.clear();
        global.clear();
        waterBefore.clear();
        words = previous == null ? body : repair;
        if (next != null && previous == null) next.spans = ranges;
        data = snapshot;
        try {
            long connectivity;
            long[] locals, globals;
            if (previous != null) {
                if (!patch(previous,changes,next,cancelled)) return null;
                connectivity = previous.connectivity;
                locals = previous.local;
                globals = previous.global;
            } else {
                int count = rows.scan(data, cancelled);
                if (count < 0) return null;
                if (edits!=null) {
                    if (next!=null) throw new IllegalStateException("Edit cache cannot own repair rows");
                    edits.begin((EditInput)data);
                }
                if (!buildCells(sx,sy,sz,cancelled,next,edits)) return null;
                if (edits!=null) edits.complete();
                connectivity = count < SectionMesh.FLOOD_THRESHOLD ? SectionMesh.OPEN
                        : count == 4096 ? 0 : flood.resolve(rows.occupied);
                locals = local.isEmpty() ? SectionMesh.NO_ENTITIES : local.toLongArray();
                globals = global.isEmpty() ? SectionMesh.NO_ENTITIES : global.toLongArray();
            }
            SectionMesh.Partition partition = null;
            if (next != null || previous != null) {
                SectionMesh interior = null;
                if (previous == null) {
                    next.separate(words,used);
                    interior = finish(connectivity,locals,globals,null);
                    // Each sealed layer has exact length. An extension's first appended
                    // vertex grows its local view without mutating the retained border.
                    words = edge;
                    for (int i=0; i<used.length; i++) {
                        edge[i] = next.layers[i];
                        used[i] = edge[i].length;
                    }
                    for (int at=0; at<next.size; at+=BorderMesh.STRIDE)
                        waterThrough(next.spans[at+3+2*BorderMesh.WATER],next.spans[at+BorderMesh.STRIDE-1]);
                    ranges = next.seal(connectivity,locals,globals);
                } else if (next != null) System.arraycopy(edge,0,next.layers,0,edge.length);
                // Extra vertices are not part of the saved border. Always call the extension,
                // and replace the allocation if either version had any extra geometry.
                System.arraycopy(used,0,before,0,used.length);
                data.extras(this);
                boolean extra = !Arrays.equals(before,used);
                if (next != null) next.hasExtras = extra;
                partition = new SectionMesh.Partition(interior,waterBefore.isEmpty()
                        ? SectionMesh.NO_VERTICES : waterBefore.toIntArray(),previous != null && unchanged && !extra);
            } else data.extras(this);
            return finish(connectivity,locals,globals,partition);
        } finally {
            if (words == edge) Arrays.fill(edge,null);
            if (previous != null) {
                for (int i=0;i<repair.length;i++)
                    if (repair[i].length>MAX_RETAINED_WORDS) repair[i]=new int[1024];
            }
            if (next != null && next.spans == ranges) next.spans = null;
            data = null;
            snapshot.afterBuild();
        }
    }

    private void waterThrough(int words, int anchor) {
        for (int i=waterBefore.size();i<words/BorderMesh.QUAD;i++) waterBefore.add(anchor);
    }

    private SectionMesh finish(long connectivity, long[] locals, long[] globals, SectionMesh.Partition partition) {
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
            if (packed == null && words == edge && edge[i].length == used[i]) {
                // Exact arrays are read-only. No draw-count override means the exchange
                // cannot recycle an array that a later repair still needs.
                layers[i] = edge[i];
            } else if (packed == null && words == body && exchange != null && exchange.transferable(i,used[i],words[i].length)) {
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
            if (words == body && (words[i].length > MAX_RETAINED_WORDS ||
                    exchange!=null && exchange.shouldTrim(i,used[i],words[i].length)))
                words[i] = new int[1024];
        }
        if (partition!=null && partition.interior()!=null) size+=partition.interior().bytes();
        return new SectionMesh(layers,connectivity,locals,globals,size,mask,bounds,drawCounts,partition);
    }

    private boolean buildCells(int sx, int sy, int sz, BooleanSupplier cancelled, BorderMesh next, EditRows edits) {
        for (z = 0; z < 16; z++) {
            if (cancelled.getAsBoolean()) return false;
            for (y = 0; y < 16; y++) {
                int bits=rows.select(data,y,z);
                if (bits==0) continue;
                if (edits!=null) {
                    System.arraycopy(used,0,before,0,used.length);
                    int mask=edits.match((EditInput)data,y,z);
                    if (mask!=0) {
                        int row=z*16+y, offset=0;
                        for (;mask!=0;mask&=mask-1) {
                            int layer=Integer.numberOfTrailingZeros(mask);
                            int n=edits.length(row,layer);
                            int at=reserve(layer,n/SectionMesh.WORDS);
                            edits.copy(row,offset,words[layer],at,n);
                            offset+=n;
                        }
                        edits.retain((EditInput)data,y,z,words,before,used,true);
                        continue;
                    }
                }
                for (; bits != 0; bits &= bits - 1) {
                    x = Integer.numberOfTrailingZeros(bits);
                    cell = Cell.index(x,y,z);
                    int flags = rows.flags(y,z,x);
                    if ((flags & Cell.BLOCK_ENTITY) != 0) {
                        (data.globalEntity(cell) ? global : local).add(Cell.block((sx<<4)+x,(sy<<4)+y,(sz<<4)+z));
                    }
                    if (next != null) System.arraycopy(used,0,before,0,used.length);
                    emit(flags,(flags & Cell.SOLID) != 0 ? rows.candidates(x) : 63);
                    if (next != null) record(next);
                }
                if (edits!=null) edits.retain((EditInput)data,y,z,words,before,used,false);
            }
        }
        return true;
    }

    private void emit(int flags, int faces) {
        if ((flags & Cell.FLUID) != 0) {
            var state = data.fluid(cell, this);
            if (state != null) fluid.emit(state, data, cell, x, y, z, this);
        }
        if ((flags & Cell.MODEL) != 0) data.quads(cell,faces,this);
    }

    private void record(BorderMesh next) {
        int dependencies = BorderInput.footprint(x,z,1) | ((BorderInput.View)data).takeDependencies();
        next.record(cell,dependencies,before,used);
    }

    private boolean patch(BorderMesh previous, int changes, BorderMesh next, BooleanSupplier cancelled) {
        ((BorderInput.View)data).beginPatch();
        if (next!=null) next.inherit(previous);
        // Reuse the full build's span scratch as a per-cell edit list. Only
        // changed layers retain emitted words. Matching cells rewind immediately.
        if (ranges.length<previous.size) {
            // Preserve the full builder's power-of-two cell capacity (at most 4096).
            int cells = Integer.highestOneBit(previous.size/BorderMesh.STRIDE-1)<<1;
            ranges = new int[cells*BorderMesh.STRIDE];
        }
        Arrays.fill(before,0);
        Arrays.fill(delta,0);
        int changed = 0;
        int[] spans = previous.spans;
        for (int at = 0; at < previous.size; at += BorderMesh.STRIDE) {
            if (cancelled.getAsBoolean()) return false;
            cell = spans[at];
            int dependencies = spans[at+1];
            int anchor = spans[at+BorderMesh.STRIDE-1];
            int mask = 0;
            if ((dependencies & changes) != 0) {
                x=Cell.x(cell);
                y=Cell.y(cell);
                z=Cell.z(cell);
                int flags = data.meshFlags(cell);
                int faces = (flags & Cell.SOLID) == 0 ? 63 : SectionRows.candidates(data,cell);
                if (faces != 0 || (flags & Cell.DIRECTIONAL) == 0 || (flags & (Cell.FLUID|Cell.BLOCK_ENTITY)) != 0)
                    emit(flags,faces);
                for (int i=0; i<used.length; i++) {
                    int p=at+2+2*i;
                    int first=spans[p], end=spans[p+1];
                    if (first==end && before[i]==used[i]) continue;
                    if (Arrays.equals(previous.layers[i],first,end,repair[i],before[i],used[i])) {
                        used[i]=before[i];
                    } else {
                        mask |= 1<<i;
                        // Link edits per layer in the unused half of each scratch row.
                        if ((changed & (1<<i))==0) firstEdit[i]=at;
                        else ranges[lastEdit[i]+1+Layer.COUNT+i]=at;
                        lastEdit[i]=at;
                        delta[i] += (used[i]-before[i])-(end-first);
                        ranges[at+1+i]=before[i]=used[i];
                    }
                }
                if (next != null)
                    dependencies = BorderInput.footprint(x,z,1) | ((BorderInput.View)data).takeDependencies();
            }
            ranges[at]=mask;
            changed |= mask;
            waterThrough(spans[at+3+2*BorderMesh.WATER]+delta[BorderMesh.WATER],anchor);
            if (next!=null) next.spans[at+1]=dependencies & next.missing;
        }
        unchanged = changed==0 && !previous.hasExtras;
        words = edge;
        for (int i=0; i<used.length; i++) {
            used[i] = previous.layers[i].length+delta[i];
            edge[i] = (changed & (1<<i))==0 ? previous.layers[i]
                    : previous.merge(i,ranges,repair[i],used[i],next,firstEdit[i],lastEdit[i]);
        }
        return true;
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
            if (words != body) words[i]=Arrays.copyOf(dst,Math.max(1024,dst.length*2));
            else if (dst.length==0) words[i]=exchange.acquire(i,Math.max(preferred[i],end));
            else if (exchange!=null && !compact) words[i]=exchange.grow(i,dst,p);
            else words[i]=Arrays.copyOf(dst,dst.length*2);
            // A cached row can span many quads, including a borrowed undersized buffer.
            if (words[i].length<end) words[i]=Arrays.copyOf(words[i],end);
        }
        return p;
    }

    private static void write(int[] dst,int p,float x,float y,float z,int rgba,int u,int v,int light) {
        dst[p] = floatToRawIntBits(x); dst[p+1] = floatToRawIntBits(y); dst[p+2] = floatToRawIntBits(z);
        dst[p+3] = rgba; dst[p+4] = u; dst[p+5] = v; dst[p+6] = light;
    }
}

package com.haikalat.check.benchmark;

import com.haikalat.benchmark.api.BenchmarkPreset;
import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.BorderInput;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.FaceCorners;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.terrain.mesh.BorderMesh;
import com.haikalat.host.renderer.terrain.mesh.MeshExchange;
import com.haikalat.host.renderer.terrain.mesh.SectionBuilder;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/** HKS1 stores occupancy only. Use solid cubes, an air halo, AO and a synthetic sky gradient. */
public final class BuildPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-build"; }

    @Override public List<String> variants() { return List.of("default", "compact", "exchange", "window", "cube", "border"); }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        return new Build(new DataInputStream(input),variant);
    }

    private static BitSet[] samples(DataInputStream data,int count) throws IOException {
        var selected = new BitSet[Math.min(count,128)];
        // skip() would bypass the digest of the input consumed by this fork.
        byte[] unused = new byte[512];
        int consumed = 0;
        for (int i=0; i<selected.length; i++) {
            int at = (int)((2L*i+1)*count/(2*selected.length));
            while (consumed < at) {
                data.readFully(unused);
                consumed++;
            }
            selected[i] = Hks.read(data);
            consumed = at+1;
        }
        for (; consumed<count; consumed++) data.readFully(unused);
        if (data.read()!=-1) throw new IOException("Trailing data");
        return selected;
    }

    private static final class Build implements Workload {
        private final SectionBuilder builder;
        private final boolean compact;
        private final MeshExchange exchange;
        private final SectionMesh[] pending;
        private final Volume[] sample;
        private final long expected;

        Build(DataInputStream data, String variant) throws IOException {
            compact = variant.equals("compact");
            boolean border = variant.equals("border");
            boolean cube = variant.equals("cube") || border;
            boolean transfer = variant.equals("exchange");
            boolean window = variant.equals("window") || border;
            exchange = window ? new MeshExchange(8) : transfer ? new MeshExchange(1) : null;
            pending = window ? new SectionMesh[32] : null;
            builder = new SectionBuilder(compact,false,exchange);
            int count = Hks.count(data);
            var masks = samples(data,count);
            sample = new Volume[masks.length];
            int[] queue = new int[4096];
            long hash = 1, bytes = 0;
            for (int i=0; i<sample.length; i++) {
                BitSet mask = masks[i];
                var volume = sample[i] = border ? BorderVolume.create(mask) : new Volume(mask,cube);
                if (cube && !border) verifyCube(mask,volume);
                int size = volume.referenceBytes();
                bytes += size;
                long visibility = mask.cardinality()<256 ? SectionMesh.OPEN : Hks.reference(mask,queue);
                hash = checksum(hash,size,visibility);
            }
            if (bytes==0) throw new IOException("Empty sample");
            expected = hash;
            System.out.println("HKS1 sections="+count+" sample="+sample.length+" bytes="+(compact ? bytes/7*5 : bytes)
                    +" checksum="+hash);
        }

        private static long checksum(long hash,int bytes,long visibility) {
            return (hash*31+bytes)*31+visibility;
        }

        /** Outside the measured load. Logical face counts alone cannot catch AO or UV mistakes. */
        private void verifyCube(BitSet mask,Volume volume) {
            var regular=builder.build(new Volume(mask,false),0,0,0,() -> false);
            var baked=builder.build(volume,0,0,0,() -> false);
            if (regular.connectivity()!=baked.connectivity() || !Arrays.deepEquals(regular.layers(),baked.layers()))
                throw new AssertionError("Predecoded cube changed vertex words or connectivity");
        }

        @Override public long execute() {
            long hash=1;
            int busy=0;
            for (var volume : sample) {
                var mesh = volume.build(builder,exchange);
                int bytes=mesh.bytes();
                if (compact && bytes>0) {
                    if (!mesh.compact(Layer.SOLID.ordinal()) || bytes%80!=0)
                        throw new AssertionError("Synthetic cubes should pack exactly");
                    bytes=bytes/5*7; // Compare logical face counts with the same reference in both variants.
                }
                hash=checksum(hash,bytes,mesh.connectivity());
                if (pending!=null) {
                    pending[busy++]=mesh;
                    if (busy==pending.length) {
                        release(busy);
                        busy=0;
                    }
                } else if (exchange!=null) exchange.release(mesh);
            }
            if (busy!=0) release(busy);
            return hash;
        }

        private void release(int count) {
            for (int i=0;i<count;i++) {
                exchange.release(pending[i]);
                pending[i]=null;
            }
        }

        @Override public void validate(long result) {
            if (result!=expected) throw new AssertionError("Face count or visibility mismatch");
        }
    }

    /** Time only the replacement of an existing border. Keep the original build,
     * complete rebuild and vertex comparison outside the timed loop. */
    public static final class Repairs implements BenchmarkPreset.WithInput {
        @Override public String id() { return "host-repair"; }
        @Override public List<String> variants() { return List.of("default","changed","solid"); }

        @Override public Workload open(String variant, InputStream input) throws IOException {
            if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
            var data = new DataInputStream(input);
            var masks = samples(data,Hks.count(data));
            var layer = variant.equals("solid") ? Layer.SOLID : Layer.CUTOUT_MIPPED;
            var sample = new Repair[masks.length];
            var builder = new SectionBuilder();
            long expected = 1;
            int changed = 0;
            for (int i=0;i<sample.length;i++) {
                var view = sample[i] = new Repair(masks[i],layer);
                var first = builder.build(view,0,0,0,()->false,null,0,view.saved);
                view.missing = 0;
                if (variant.equals("changed")) view.hideOneFace(masks[i]);
                var patch = view.repair(builder);
                if (!patch.unchanged()) changed++;
                var full = builder.build(view,0,0,0,()->false);
                var interior = first.partition().interior();
                var reference = layer==Layer.SOLID ? first : interior.bytes()==0 ? full : SectionMesh.EMPTY;
                if (!Arrays.deepEquals(reference.layers(),patch.layers()) || patch.unchanged()!=(view.hidden<0)
                        || patch.bytes()+interior.bytes()!=full.bytes() || patch.connectivity()!=full.connectivity())
                    throw new AssertionError("Border mismatch at sample "+i);
                expected = checksum(expected,patch);
            }
            System.out.println("HKS1 repairs="+sample.length+" layer="+layer+" changed="+changed+" checksum="+expected);
            long reference = expected;
            return new Workload() {
                @Override public long execute() {
                    long hash = 1;
                    for (var view:sample) hash = checksum(hash,view.repair(builder));
                    return hash;
                }
                @Override public void validate(long result) {
                    if (result!=reference) throw new AssertionError("Repair count or geometry mismatch");
                }
            };
        }

        private static long checksum(long hash,SectionMesh patch) {
            return Build.checksum(hash,patch.bytes(),patch.connectivity())*31+(patch.unchanged()?1:0);
        }
    }

    private static final class Repair extends Volume implements BorderInput.View {
        final BorderMesh saved = new BorderMesh(BorderInput.column(1,0));
        final Layer layer;
        int missing = saved.missing, hidden = -1;
        Repair(BitSet mask,Layer layer) { super(mask,true); this.layer=layer; }
        @Override public int missingColumns() { return missing; }
        void hideOneFace(BitSet mask) {
            for (int i=15;i<4096;i+=16) if (mask.get(i)) {
                hidden = Cell.index(15,i>>8,(i>>4)&15);
                return;
            }
        }
        @Override public void quads(int cell,int mask,SectionInput.ModelSink sink) {
            if (cell==hidden) mask &= ~Face.EAST.bit;
            for (int bits=mask; bits!=0; bits&=bits-1) {
                int side=Integer.numberOfTrailingZeros(bits);
                var face = Volume.FACES[side];
                sink.cube(layer,face,Volume.CUBE[side],-1,.8f,true,face,Volume.CORNERS[side]);
            }
        }
        SectionMesh repair(SectionBuilder builder) {
            return builder.build(this,0,0,0,()->false,saved,saved.missing,null);
        }
    }

    /** The missing east column resolves to air. The replacement must leave the
     * geometry unchanged, including the stable interior and all boundary faces. */
    private static final class BorderVolume extends Volume implements BorderInput.View {
        private static final int EAST = BorderInput.column(1,0);
        private int missing;

        // Returning Volume keeps older renderer JARs usable for the existing presets.
        static Volume create(BitSet mask) { return new BorderVolume(mask); }
        private BorderVolume(BitSet mask) { super(mask,true); }
        @Override public int missingColumns() { return missing; }

        @Override SectionMesh build(SectionBuilder builder,MeshExchange exchange) {
            missing = EAST;
            var saved = new BorderMesh(missing);
            var first = builder.build(this,0,0,0,() -> false,null,0,saved);
            missing = 0;
            var repaired = builder.build(this,0,0,0,() -> false,saved,EAST,null);
            if (first.bytes()!=repaired.bytes()+first.partition().interior().bytes()
                    || first.connectivity()!=repaired.connectivity()) throw new AssertionError("Border mismatch");
            exchange.release(repaired);
            return first;
        }
    }

    private static class Volume implements SectionInput.Snapshot {
        SectionMesh build(SectionBuilder builder,MeshExchange exchange) { return builder.build(this,0,0,0,() -> false); }
        private static final Face[] FACES = Face.values();
        private static final int[][] CUBE = new int[6][32];
        private static final int[] CORNERS = new int[6];
        private final boolean cube;
        private static final int BLOCK = Cell.FULL|Cell.SOLID|Cell.BLOCKS_LIGHT|Cell.MODEL;
        private final int[] flags = new int[Cell.COUNT];

        static {
            for (Face normal : FACES) {
                int[] face = CUBE[normal.ordinal()];
                for (int i=0; i<4; i++) {
                    float u=(i==1 || i==2) ? 1:0, v=i<2 ? 0:1;
                    face[8*i]   = Float.floatToRawIntBits(normal.x==0 ? u : Math.max(0,normal.x));
                    face[8*i+1] = Float.floatToRawIntBits(normal.y==0 ? v : Math.max(0,normal.y));
                    face[8*i+2] = Float.floatToRawIntBits(normal.z==0 ? (normal.x==0?v:u) : Math.max(0,normal.z));
                    face[8*i+3] = -1;
                    face[8*i+4] = Float.floatToRawIntBits(u);
                    face[8*i+5] = Float.floatToRawIntBits(v);
                }
                int order=FaceCorners.order(normal,face);
                if (order==FaceCorners.GENERAL) throw new AssertionError("Unrecognized synthetic cube");
                CORNERS[normal.ordinal()]=order;
            }
        }

        Volume(BitSet occupied,boolean cube) {
            this.cube=cube;
            Arrays.fill(flags,Cell.AIR);
            for (int i=occupied.nextSetBit(0); i>=0; i=occupied.nextSetBit(i+1)) {
                flags[Cell.index(i&15,i>>8,(i>>4)&15)] = cube ? BLOCK|Cell.DIRECTIONAL : BLOCK;
            }
        }

        int referenceBytes() {
            int faces = 0;
            for (int i=0; i<flags.length; i++) {
                if (flags[i]==Cell.AIR) continue;
                for (Face face : FACES) if (flags[i+face.step]==Cell.AIR) faces++;
            }
            return faces*4*SectionMesh.WORDS*Integer.BYTES;
        }

        @Override public void quads(int cell,int mask,SectionInput.ModelSink sink) {
            for (int bits=mask; bits!=0; bits&=bits-1) {
                int side=Integer.numberOfTrailingZeros(bits);
                if (cube) sink.cube(Layer.SOLID,FACES[side],CUBE[side],-1,.8f,true,FACES[side],CORNERS[side]);
                else sink.quad(Layer.SOLID,FACES[side],CUBE[side],-1,.8f,true,0,0,0);
            }
        }

        @Override public int[] decodedFlags() { return cube ? flags : null; }
        @Override public int flags(int cell) { return flags[cell]; }
        @Override public int light(int cell) { return Math.clamp(Cell.y(cell),0,15)<<20; }
        @Override public float ambient(int cell) { return flags[cell]==Cell.AIR?1f:.2f; }
        @Override public float shade(Face face) { return .8f; }
        @Override public boolean globalEntity(int cell) { throw new AssertionError(); }
        @Override public float fluidHeight(int cell,int id) { throw new AssertionError(); }
        @Override public SectionInput.Fluid fluid(int cell,SectionInput.VertexSink sink) { throw new AssertionError(); }
        @Override public void extras(SectionInput.VertexSink sink) {}
    }
}

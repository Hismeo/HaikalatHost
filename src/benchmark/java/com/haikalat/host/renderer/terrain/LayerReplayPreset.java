package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/** Stock section identities and layer membership during travel. No VBO, arena or GL timing. */
public final class LayerReplayPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-layer-replay"; }
    @Override public List<String> variants() { return List.of("strict", "recheck", "masks", "project", "bits-scan", "words-scan"); }

    private enum Layer { SOLID, MIPPED, CUTOUT, TRANSLUCENT, TRIPWIRE }
    private static final Layer[] TYPES = Layer.values();
    private static final int LIMIT = 4096;

    private static final class Mesh {
        final int stamp;
        final ObjectArraySet<Layer> layers = new ObjectArraySet<>();
        Mesh(int stamp) {
            this.stamp = stamp;
            for (Layer layer : TYPES) if ((stamp & 1 << layer.ordinal()) != 0) layers.add(layer);
        }
    }

    private static final class Section {
        final AtomicReference<Mesh> current = new AtomicReference<>();
        Mesh parsed, cached;
        int known, occupied;

        Mesh get() { return current.get(); }

        int mask(Mesh mesh) {
            if (mesh.layers.isEmpty()) return 0;
            if (cached != mesh || known != 31) {
                cached = mesh;
                known = 31;
                occupied = 0;
                for (Layer layer : TYPES) if (mesh.layers.contains(layer)) occupied |= 1 << layer.ordinal();
            }
            return occupied;
        }

        // Model the lazy per-compiled-section lookup in RenderSectionMixin.
        boolean has(Mesh mesh, Layer layer) {
            if (cached != mesh) {
                cached = mesh;
                known = occupied = 0;
            }
            int bit = 1 << layer.ordinal();
            if ((known & bit) == 0) {
                if (mesh.layers.contains(layer)) occupied |= bit;
                known |= bit;
            }
            return (occupied & bit) != 0;
        }
    }

    private record Publication(Section section, Mesh mesh) {}
    private record Frame(ObjectArrayList<Section> sections, Publication[] changes, long expected) {}

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        var data = new DataInputStream(input);
        if (data.readInt() != 0x484c5231) throw new IOException("Expected HLR1 layer capture");
        int count = data.readInt();
        if (count < 32 || count > 512) throw new IOException("Invalid frame count " + count);
        var frames = new Frame[count];
        var pool = new Section[32768];
        int publications = 0;
        for (int f = 0; f < count; f++) {
            int n = data.readInt();
            if (n < 0 || n > LIMIT) throw new IOException("Unsupported visible section count " + n);
            var sections = new ObjectArrayList<Section>(n);
            var changes = new ArrayList<Publication>();
            for (int i = 0; i < n; i++) {
                int id = data.readInt(), stamp = data.readInt();
                if (id < 0 || id >= pool.length) throw new IOException("Invalid section " + id);
                if (pool[id] == null) pool[id] = new Section();
                Section section = pool[id];
                if (section.parsed == null || section.parsed.stamp != stamp) {
                    if ((stamp >>> 5) != ++publications || publications > 131072)
                        throw new IOException("Invalid publication at frame " + f);
                    section.parsed = new Mesh(stamp);
                    changes.add(new Publication(section, section.parsed));
                }
                sections.add(section);
            }
            // Independent oracle directly from the occupancy flags. Order includes reverse translucency.
            long expected = 0;
            for (int layer = 0; layer < 4; layer++) {
                long draws = 0;
                boolean wire = false;
                for (int i = 0; i < n; i++) {
                    int stamp = sections.get(layer == 3 ? n - i - 1 : i).parsed.stamp;
                    if ((stamp & 1 << layer) != 0) draws = draws * 31 + stamp;
                    if (layer == 0 && (stamp & 16) != 0) wire = true;
                }
                expected = 37 * expected + (wire ? ~draws : draws);
            }
            frames[f] = new Frame(sections, changes.toArray(Publication[]::new), expected);
        }
        if (data.read() != -1) throw new IOException("Trailing layer data");
        if (variant.endsWith("-scan")) return new ScanReplay(frames, variant.equals("words-scan"));
        return new Replay(frames, !variant.equals("strict"), variant.equals("masks"), variant.equals("project"));
    }

    /** Isolate a full ordered walk from publication checks, changes and resident replay. */
    private static final class ScanReplay implements Workload {
        private record Rows(int[] stamps, BitSet[] bits, LayerRows[] words, long expected) {}
        private final Rows[] samples;
        private final LayerRows.Scan scan = new LayerRows.Scan();
        private final boolean grouped;
        private int index;

        ScanReplay(Frame[] frames, boolean grouped) {
            this.grouped = grouped;
            samples = new Rows[frames.length];
            for (int f = 0; f < frames.length; f++) {
                var frame = frames[f];
                for (var change : frame.changes) change.section.current.set(change.mesh);
                int[] stamps = new int[frame.sections.size()];
                var bits = new BitSet[5];
                var words = new LayerRows[5];
                for (int i = 0; i < 5; i++) {
                    bits[i] = new BitSet(stamps.length);
                    words[i] = new LayerRows(stamps.length);
                }
                for (int i = 0; i < stamps.length; i++) {
                    stamps[i] = frame.sections.get(i).get().stamp;
                    for (int layer = 0; layer < 5; layer++) {
                        if ((stamps[i] & 1 << layer) == 0) continue;
                        bits[layer].set(i);
                        words[layer].flip(i);
                    }
                }
                samples[f] = new Rows(stamps, bits, words, frame.expected);
                validate(execute());
            }
        }

        @Override public void reset() { index = 0; }
        @Override public long execute() {
            if (index == samples.length) index = 0;
            Rows rows = samples[index++];
            long result = 0;
            for (int l = 0; l < 4; l++) {
                long draws = 0;
                boolean reverse = l == 3;
                if (grouped) {
                    scan.start(rows.words[l], rows.stamps.length, reverse);
                    for (int i = scan.next(); i >= 0; i = scan.next()) draws = draws * 31 + rows.stamps[i];
                } else {
                    BitSet bits = rows.bits[l];
                    int pos = reverse ? rows.stamps.length - 1 : 0;
                    for (int i = reverse ? bits.previousSetBit(pos) : bits.nextSetBit(pos); i >= 0;
                         i = reverse ? bits.previousSetBit(i - 1) : bits.nextSetBit(i + 1))
                        draws = draws * 31 + rows.stamps[i];
                }
                boolean wire = l == 0 && !(grouped ? rows.words[4].isEmpty() : rows.bits[4].isEmpty());
                result = 37 * result + (wire ? ~draws : draws);
            }
            return result;
        }
        @Override public void validate(long result) {
            if (samples[index - 1].expected != result) throw new IllegalStateException("Incorrect scan order");
        }
    }

    private static final class Pass {
        final Layer type;
        final boolean reverse;
        final ResidentRun<Section> run = new ResidentRun<>(LIMIT);
        final Predicate<Mesh> empty;
        long previous, version = -1;

        Pass(Layer type) {
            this.type = type;
            reverse = type == Layer.TRANSLUCENT;
            empty = mesh -> !mesh.layers.contains(type) && (type != Layer.SOLID || !mesh.layers.contains(Layer.TRIPWIRE));
        }

        long project(ObjectArrayList<Section> visible, VisibleLayers<Section, Mesh> layers) {
            int layer = type.ordinal();
            if (!layers.capture(visible.listIterator(reverse ? visible.size() : 0), reverse))
                throw new IllegalStateException("Unsupported layer input");
            if (version != layers.version(layer)) {
                long draws = 0;
                int start = reverse ? layers.size() - 1 : 0;
                for (int row = layers.next(layer, start, reverse); row >= 0;
                     row = layers.next(layer, row + (reverse ? -1 : 1), reverse))
                    draws = draws * 31 + layers.mesh(row).stamp;
                previous = draws;
                version = layers.version(layer);
            }
            return type == Layer.SOLID && !layers.empty(VisibleLayers.TRIPWIRE) ? ~previous : previous;
        }

        long visit(ObjectArrayList<Section> visible, boolean recheck, boolean masks) {
            var cursor = visible.listIterator(reverse ? visible.size() : 0);
            if (run.consumeIfCurrent(cursor, reverse, Section::get, recheck ? empty : null)) return previous;
            run.reset();
            long draws = 0;
            Section tail = null;
            boolean wire = false;
            int count = 0;
            while (reverse ? cursor.hasPrevious() : cursor.hasNext()) {
                Section section = reverse ? cursor.previous() : cursor.next();
                Mesh mesh = section.get();
                run.append(section, mesh);
                if (!mesh.layers.isEmpty() && type == Layer.SOLID && !wire)
                    wire = masks ? section.has(mesh, Layer.TRIPWIRE) : mesh.layers.contains(Layer.TRIPWIRE);
                if (mesh.layers.isEmpty() || !section.has(mesh, type)) {
                    if (recheck) run.markEmpty();
                    continue;
                }
                draws = draws * 31 + mesh.stamp;
                count++;
                tail = section;
            }
            if (tail != null) run.publish(1, 0, 0, 0, count, tail, 0, 0, 0);
            previous = wire ? ~draws : draws;
            return previous;
        }
    }

    private static final class Replay implements Workload {
        final Frame[] frames;
        final Pass[] passes = {new Pass(Layer.SOLID), new Pass(Layer.MIPPED), new Pass(Layer.CUTOUT), new Pass(Layer.TRANSLUCENT)};
        final boolean recheck, masks;
        final VisibleLayers<Section, Mesh> layers;
        int index;

        Replay(Frame[] frames, boolean recheck, boolean masks, boolean project) {
            this.frames = frames;
            this.recheck = recheck;
            this.masks = masks;
            layers = project ? new VisibleLayers<>(LIMIT, Section::get, Section::mask) : null;
            for (int f = 0; f < frames.length; f++) validate(execute());
        }

        @Override public void reset() { index = 0; }
        @Override public long execute() {
            if (index == frames.length) index = 0;
            if (index == 0) {
                if (layers == null) for (Pass pass : passes) pass.run.reset();
                else layers.clear();
            }
            Frame frame = frames[index++];
            for (Publication change : frame.changes) change.section.current.set(change.mesh);
            long result = 0;
            for (Pass pass : passes) result = 37 * result + (layers == null
                    ? pass.visit(frame.sections, recheck, masks) : pass.project(frame.sections, layers));
            return result;
        }

        @Override public void validate(long result) {
            if (frames[index - 1].expected != result) throw new IllegalStateException("Changed layer order at " + (index - 1));
        }
    }
}

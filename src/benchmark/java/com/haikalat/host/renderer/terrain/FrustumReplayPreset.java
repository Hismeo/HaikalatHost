package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;

/** Replay actual 1.21.1 section boxes and post-offset frusta from the reference client. */
public final class FrustumReplayPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-frustum"; }
    @Override public List<String> variants() { return List.of("stock", "flat", "packed", "tiles", "fused", "grouped"); }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        int mode = variants().indexOf(variant);
        if (mode < 0) throw new IllegalArgumentException(variant);
        var data = new DataInputStream(input);
        if (data.readInt() != 0x48465231 || data.readInt() != 32) throw new IOException("Expected a 32-view HFR1 capture");
        var views = new View[32];
        var world = new LinkedHashSet<Node>();
        for (int frame = 0; frame < views.length; frame++) {
            double x = data.readDouble(), y = data.readDouble(), z = data.readDouble();
            float[] matrix = new float[16];
            for (int i = 0; i < 16; i++) matrix[i] = data.readFloat();
            var clip = new FrustumIntersection(new Matrix4f().set(matrix));
            View view = views[frame] = new View(clip, x, y, z, new ArrayList<>());
            int n = data.readInt();
            if (n < 1 || n > 65536) throw new IOException("Invalid graph size " + n);
            var allocations = new ArrayList<Section>();
            if (frame == 0) {
                for (int i = 0; i < n; i++) allocations.add(new Section());
                Collections.shuffle(allocations, new Random(42));
            }
            for (int i = 0; i < n; i++) {
                int bx = data.readInt(), by = data.readInt(), bz = data.readInt();
                var box = new Box(bx, by, bz, bx + 16, by + 16, bz + 16);
                if (data.readUnsignedByte() != (view.visible(box) ? 1 : 0))
                    throw new IOException("Stock frustum mismatch at view " + frame + " section " + i);
                if (frame == 0) {
                    var section = allocations.get(i);
                    section.box = box;
                    world.add(new Node(section));
                }
            }
            // Measure the stable graph case, including its complete identity check. Async changes to
            // later graphs must not give one algorithm a smaller set than the other.
            for (var node : world) if (view.visible(node.section.box)) view.expected.add(node.section);
        }
        if (data.read() != -1) throw new IOException("Trailing frustum capture data");
        return new Replay(world, views, mode);
    }

    private record Box(double x, double y, double z, double x1, double y1, double z1) {}
    private static final class Section { Box box; }
    private record Node(Section section) {}
    private record View(FrustumIntersection clip, double x, double y, double z, List<Section> expected) {
        boolean visible(Box b) {
            return clip.testAab((float) (b.x - x), (float) (b.y - y), (float) (b.z - z),
                    (float) (b.x1 - x), (float) (b.y1 - y), (float) (b.z1 - z));
        }
    }

    private static final class Replay implements Workload {
        private final LinkedHashSet<Node> graph;
        private final int[] origins;
        private final ObjectArrayList<Section> output;
        private final Section[] sections;
        private final Object[] nodes;
        private final Box[] boxes, groups;
        private final int[] groupIds, states;
        private final View[] views;
        private final int mode;
        private int frame;

        Replay(LinkedHashSet<Node> graph, View[] views, int mode) {
            this.graph = graph;
            this.views = views;
            this.mode = mode;
            origins = new int[3 * graph.size()];
            output = new ObjectArrayList<>(graph.size());
            sections = new Section[graph.size()];
            nodes = graph.toArray();
            boxes = new Box[graph.size()];
            groupIds = new int[graph.size()];
            var groupIndex = new HashMap<Box, Integer>();
            int i = 0;
            for (var node : graph) {
                var box = node.section.box;
                sections[i] = node.section;
                boxes[i] = box;
                origins[3 * i] = (int) box.x;
                origins[3 * i + 1] = (int) box.y;
                origins[3 * i + 2] = (int) box.z;
                int x = (int) box.x & ~63, y = (int) box.y & ~63, z = (int) box.z & ~63;
                var group = new Box(x, y, z, x + 64, y + 64, z + 64);
                groupIds[i++] = groupIndex.computeIfAbsent(group, k -> groupIndex.size());
            }
            groups = new Box[groupIndex.size()];
            groupIndex.forEach((group, id) -> groups[id] = group);
            states = new int[groups.length];
            for (int f = 0; f < views.length; f++) validate(execute());
        }

        @Override public void reset() { frame = 0; }

        @Override public long execute() {
            var view = views[frame++ & 31];
            output.clear();
            if (mode == 0) {
                for (var node : graph) if (view.visible(node.section.box)) output.add(node.section);
            } else if (mode == 4) {
                int i = 0;
                for (var node : graph) {
                    if (nodes[i] != node) throw new IllegalStateException("Graph mismatch");
                    selectPacked(view, i++);
                }
            } else if (mode == 5) {
                selectTiles(view);
            } else {
                int index = 0;
                for (var node : graph) if (nodes[index++] != node) throw new IllegalStateException("Graph mismatch");
                if (mode == 1) {
                    for (int i = 0; i < boxes.length; i++) if (view.visible(boxes[i])) output.add(sections[i]);
                } else if (mode == 2) {
                    for (int i = 0; i < sections.length; i++) selectPacked(view, i);
                } else {
                    selectTiles(view);
                }
            }
            return output.size();
        }

        private void selectPacked(View view, int i) {
            int p = 3 * i, x = origins[p], y = origins[p + 1], z = origins[p + 2];
            if (view.clip.testAab((float) (x - view.x), (float) (y - view.y), (float) (z - view.z),
                    (float) (x + 16 - view.x), (float) (y + 16 - view.y), (float) (z + 16 - view.z)))
                output.add(sections[i]);
        }

        private void selectTiles(View view) {
            for (int i = 0; i < groups.length; i++) {
                var b = groups[i];
                states[i] = view.clip.intersectAab((float) (b.x - view.x), (float) (b.y - view.y), (float) (b.z - view.z),
                        (float) (b.x1 - view.x), (float) (b.y1 - view.y), (float) (b.z1 - view.z));
            }
            if (mode == 5) {
                int i = 0;
                for (var node : graph) {
                    if (nodes[i] != node) throw new IllegalStateException("Graph mismatch");
                    selectMember(view, i++);
                }
            } else {
                for (int i = 0; i < boxes.length; i++) selectMember(view, i);
            }
        }

        private void selectMember(View view, int i) {
            int state = states[groupIds[i]];
            if (state == FrustumIntersection.INSIDE || state == FrustumIntersection.INTERSECT && view.visible(boxes[i]))
                output.add(sections[i]);
        }

        @Override public void validate(long result) {
            var expected = views[(frame - 1) & 31].expected;
            if (expected.size() != result || !expected.equals(output)) throw new IllegalStateException("Section order mismatch");
        }
    }
}

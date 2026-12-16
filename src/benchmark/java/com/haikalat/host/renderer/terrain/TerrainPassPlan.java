package com.haikalat.host.renderer.terrain;

import com.haikalat.host.renderer.terrain.OpaqueTrace.Draw;
import com.haikalat.host.renderer.terrain.OpaqueTrace.View;
import com.kaleblangley.haikalat.backend.buffer.BufferUploadTarget;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.graph.HostPassPipeline;
import com.kaleblangley.haikalat.rendering.geometry.IndexedDraw;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Lab only. A capture is one world. The trace compiler assigns dense handles and
 * derives descriptor edits, never mesh versions. Only visible handles are resolved.
 * The caller must submit or discard a recording before changing the bindings.
 */
final class TerrainPassPlan {
    private record Key(int layer, int x, int y, int z) {}
    private record Edit(int handle, Draw value) {}
    record Step(View input, int[][] visible, Edit[] changes) {
        int changed() { return changes.length; }
    }
    record Binding(int program, int[] arrays, BufferUploadTarget indirect) {}

    final Step[] steps;
    final Layer[] layers = new Layer[3];
    final int blocks, maxIndices;
    private final Draw[] scene;

    TerrainPassPlan(View[] trace) {
        var handles = new HashMap<Key, Integer>();
        var previous = new ArrayList<Draw>();
        int[] capacities = new int[3];
        int n = 0, max = 0;
        steps = new Step[trace.length];
        for (int f = 0; f < steps.length; f++) {
            var view = trace[f];
            var changes = new ArrayList<Edit>();
            var visible = new int[3][];
            for (int l = 0; l < 3; l++) {
                Draw[] draws = view.layers()[l];
                capacities[l] = Math.max(capacities[l], draws.length);
                visible[l] = new int[draws.length];
                for (int i = 0; i < draws.length; i++) {
                    Draw d = draws[i];
                    int id = handles.computeIfAbsent(new Key(l, d.x(), d.y(), d.z()), k -> {
                        previous.add(null);
                        return previous.size() - 1;
                    });
                    visible[l][i] = id;
                    if (!d.equals(previous.set(id, d))) changes.add(new Edit(id, d));
                    n = Math.max(n, d.block() + 1);
                    max = Math.max(max, d.count());
                }
            }
            steps[f] = new Step(view, visible, changes.toArray(Edit[]::new));
        }
        blocks = n;
        maxIndices = max;
        scene = new Draw[handles.size()];
        for (int l = 0; l < 3; l++) layers[l] = new Layer(capacities[l]);
    }

    int handles() { return scene.length; }

    // Control: feed a ready-to-draw snapshot straight to the same encoder.
    void direct(Step step) {
        for (int l = 0; l < layers.length; l++) {
            var layer = layers[l];
            layer.begin();
            for (Draw d : step.input.layers()[l]) layer.append(d, step.input);
            layer.end();
        }
    }

    // Run steps in capture order. Each handle's first observation is always an edit.
    void prepare(Step step, boolean incremental) {
        if (incremental) {
            for (Edit e : step.changes) scene[e.handle] = e.value;
        } else {
            for (int l = 0; l < layers.length; l++) {
                int[] ids = step.visible[l];
                Draw[] input = step.input.layers()[l];
                for (int i = 0; i < ids.length; i++) scene[ids[i]] = input[i];
            }
        }
        for (int l = 0; l < layers.length; l++) layers[l].encode(scene, step.visible[l], step.input);
    }

    /** Publish once per contiguous segment. Callbacks resolve the current layer at record time. */
    HostPassPipeline publish(int begin, int end) {
        List<HostPassPipeline.Pass> passes = new ArrayList<>();
        for (int l = begin; l < end; l++) {
            Layer layer = layers[l];
            passes.add(new HostPassPipeline.Pass("opaque-" + l, (target, commands) -> layer.record(commands)));
        }
        var pipeline = new HostPassPipeline();
        pipeline.stage(passes);
        pipeline.publish();
        return pipeline;
    }

    static final class Layer {
        final ByteBuffer commands, offsets;
        final BlockRuns runs;
        private final SolidDrawBatch batch;
        Binding binding;

        Layer(int capacity) {
            commands = ByteBuffer.allocateDirect(capacity * SolidDrawBatch.COMMAND_BYTES).order(ByteOrder.nativeOrder());
            offsets = ByteBuffer.allocateDirect(capacity * SolidDrawBatch.OFFSET_BYTES).order(ByteOrder.nativeOrder());
            runs = new BlockRuns(capacity);
            batch = new SolidDrawBatch(capacity, commands, offsets, false);
        }

        void encode(Draw[] scene, int[] visible, View view) {
            begin();
            for (int id : visible) append(scene[id], view);
            end();
        }

        private void begin() {
            batch.reset();
            runs.reset();
        }

        private void append(Draw d, View view) {
            batch.append(d.count(), d.base(), d.x(), d.y(), d.z(), view.x(), view.y(), view.z());
            runs.append(d.block());
        }

        private void end() {
            batch.commandsForUpload();
            batch.offsetsForUpload();
        }

        void record(CommandBuffer buffer) {
            if (runs.size() == 0) return;
            buffer.useProgram(binding.program);
            for (int i = 0; i < runs.size(); i++) {
                buffer.bindVertexArray(binding.arrays[runs.block(i)])
                        .multiDrawIndexedIndirect(IndexedDraw.Topology.TRIANGLES, IndexedDraw.IndexType.UINT32,
                                binding.indirect, runs.offset(i), runs.count(i), 0);
            }
        }

        /** Compare every word with the original snapshot, independent of handles and the delta compiler. */
        void check(View view, int layer) {
            Draw[] input = view.layers()[layer];
            int run = -1;
            for (int i = 0; i < input.length; i++) {
                Draw d = input[i];
                int a = i * 20, b = i * 12;
                if (i == 0 || input[i - 1].block() != d.block()) run++;
                if (run >= runs.size() || runs.block(run) != d.block() || i < runs.start(run) || i >= runs.end(run)
                        || runs.offset(run) != 20L * runs.start(run)
                        || commands.getInt(a) != d.count() || commands.getInt(a + 4) != 1
                        || commands.getInt(a + 8) != 0 || commands.getInt(a + 12) != d.base()
                        || commands.getInt(a + 16) != i || offsets.getFloat(b) != (float) (d.x() - view.x())
                        || offsets.getFloat(b + 4) != (float) (d.y() - view.y())
                        || offsets.getFloat(b + 8) != (float) (d.z() - view.z()))
                    throw new IllegalStateException("Wrong draw " + i + " in layer " + layer);
            }
            if (commands.limit() != input.length * 20 || offsets.limit() != input.length * 12
                    || runs.size() != run + 1 || run >= 0 && runs.end(run) != input.length)
                throw new IllegalStateException("Wrong draw span");
        }
    }
}

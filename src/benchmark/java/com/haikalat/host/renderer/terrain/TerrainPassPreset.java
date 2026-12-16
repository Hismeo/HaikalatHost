package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;
import com.kaleblangley.haikalat.backend.buffer.BufferUploadTarget;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.graph.HostPassPipeline;
import com.kaleblangley.haikalat.core.presentation.PresentationTarget;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/** CPU only. Nonzero stand-in names are never submitted. The independent GL probe uses real bindings. */
public final class TerrainPassPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-terrain-plan"; }
    @Override public List<String> variants() { return List.of("layers", "chain", "delta", "direct"); }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        return new Replay(new TerrainPassPlan(OpaqueTrace.read(input)), variant);
    }

    private static final class Replay implements Workload {
        private final CommandBuffer buffer = new CommandBuffer();
        private final PresentationTarget target = PresentationTarget.defaultFramebuffer(64, 64);
        private final TerrainPassPlan plan;
        private final HostPassPipeline chain;
        private final boolean delta, direct;

        Replay(TerrainPassPlan plan, String variant) {
            this.plan = plan;
            for (int i = 0; i < plan.layers.length; i++) {
                var layer = plan.layers[i];
                int[] arrays = new int[plan.blocks];
                for (int b = 0; b < arrays.length; b++) arrays[b] = 1 + i * plan.blocks + b;
                layer.binding = new TerrainPassPlan.Binding(i + 1, arrays,
                        BufferUploadTarget.borrowed(i + 1, layer.commands.capacity()));
            }
            delta = variant.equals("delta");
            direct = variant.equals("direct");
            chain = variant.equals("layers") ? null : plan.publish(0, 3);
        }

        @Override public long execute() { return replay(false); }

        private long replay(boolean check) {
            long hash = 0;
            for (var step : plan.steps) {
                if (direct) plan.direct(step);
                else plan.prepare(step, delta);
                int count = 0;
                if (chain == null) {
                    for (var layer : plan.layers) {
                        layer.record(buffer);
                        count += buffer.commandCount();
                        buffer.reset();
                    }
                } else {
                    chain.recordInto(target, buffer);
                    count = buffer.commandCount();
                    buffer.reset();
                }
                hash = hash * 31 + count;
                if (check) {
                    int expected = 0;
                    for (int l = 0; l < plan.layers.length; l++) {
                        var layer = plan.layers[l];
                        layer.check(step.input(), l);
                        if (layer.runs.size() > 0) expected += 1 + 2 * layer.runs.size();
                    }
                    if (count != expected) throw new IllegalStateException("Lost or extra Core commands");
                }
            }
            return hash;
        }

        @Override public void validate(long result) {
            if (result != replay(true)) throw new IllegalStateException("Unstable recording");
        }

        @Override public void close() {
            if (chain != null) chain.close();
        }
    }
}

package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;
import com.haikalat.host.renderer.terrain.OpaqueTrace.Draw;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Replay fully virtual opaque VAOs in recorded order, without a game or GL context.
 * Both variants encode every command and consume identical maximal contiguous runs.
 * Cached run boundaries are an offline lower bound, not a proposal to reuse stale draws. */
public final class BlockRunsPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-block-runs"; }
    @Override public List<String> variants() { return List.of("cached", "inline"); }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        var passes = new ArrayList<Pass>();
        for (var view : OpaqueTrace.read(input)) {
            for (Draw[] draws : view.layers()) {
                if (draws.length != 0) passes.add(new Pass(draws, view.x(), view.y(), view.z()));
            }
        }
        return new Replay(passes.toArray(Pass[]::new), variant.equals("inline"));
    }

    private static final class Pass {
        final Draw[] draws;
        final BlockRuns runs;
        final ByteBuffer commands, offsets;
        final SolidDrawBatch batch;
        final double x, y, z;

        Pass(Draw[] draws, double x, double y, double z) {
            this.draws = draws;
            this.x = x;
            this.y = y;
            this.z = z;
            commands = ByteBuffer.allocateDirect(draws.length * 20).order(ByteOrder.nativeOrder());
            offsets = ByteBuffer.allocateDirect(draws.length * 12).order(ByteOrder.nativeOrder());
            batch = new SolidDrawBatch(draws.length, commands, offsets, false);
            runs = new BlockRuns(draws.length);
            for (var draw : draws) runs.append(draw.block());
        }

        long encode(boolean inline) {
            batch.reset();
            if (inline) runs.reset();
            for (var d : draws) {
                batch.append(d.count(), d.base(), d.x(), d.y(), d.z(), x, y, z);
                if (inline) runs.append(d.block());
            }
            long h = batch.commandsForUpload().remaining() + batch.offsetsForUpload().remaining();
            for (int r = 0; r < runs.size(); r++)
                h = h * 31 + ((long) runs.block(r) << 32) + runs.offset(r) * 8192 + runs.count(r);
            return h;
        }

        void check() {
            int run = 0;
            for (int i = 0; i < draws.length; i++) {
                Draw d = draws[i];
                int a = i * 20, b = i * 12;
                if (commands.getInt(a) != d.count() || commands.getInt(a + 4) != 1 || commands.getInt(a + 8) != 0
                        || commands.getInt(a + 12) != d.base() || commands.getInt(a + 16) != i
                        || offsets.getFloat(b) != (float) (d.x() - x) || offsets.getFloat(b + 4) != (float) (d.y() - y)
                        || offsets.getFloat(b + 8) != (float) (d.z() - z))
                    throw new IllegalStateException("Wrong MDI command or offset at draw " + i);
                if (i > 0 && draws[i - 1].block() != d.block()) run++;
                if (run >= runs.size() || runs.block(run) != d.block() || i < runs.start(run) || i >= runs.end(run)
                        || runs.offset(run) != 20L * runs.start(run))
                    throw new IllegalStateException("Changed block ordering at draw " + i);
            }
            if (runs.size() != run + 1 || runs.end(run) != draws.length)
                throw new IllegalStateException("Trailing draws");
        }
    }

    private record Replay(Pass[] passes, boolean inline) implements Workload {
        @Override public long execute() {
            long result = 0;
            for (Pass pass : passes) result = result * 31 + pass.encode(inline);
            return result;
        }
        @Override public void validate(long result) {
            for (Pass pass : passes) pass.check();
        }
    }
}

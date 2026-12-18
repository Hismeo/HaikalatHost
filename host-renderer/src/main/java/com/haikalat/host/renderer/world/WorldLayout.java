package com.haikalat.host.renderer.world;

import com.kaleblangley.haikalat.graph.compiler.PassDependencyCompiler;
import com.kaleblangley.haikalat.graph.compiler.PassDependencyCompiler.PassSpec;
import java.util.ArrayList;
import java.util.List;
import static com.haikalat.host.renderer.world.WorldPass.*;

public final class WorldLayout {
    public interface View {
        void issue(WorldPass pass);
        boolean separate();
    }
    private static final WorldPass[] FRONT = order(PREPARE, SKY, VISIBILITY, BUILD, SOLID, MIPPED,
            CUTOUT, ENTITIES, BLOCK_ENTITIES, DAMAGE, OVERLAYS);
    private static final WorldPass[] MAIN = order(SOLID_PARTICLES, TRANSLUCENT, FLUSH,
            TRIPWIRE, PARTICLES, CLOUDS, WEATHER, DEBUG);
    private static final WorldPass[] SEPARATE = order(FLUSH, TRANSLUCENT,
            TRIPWIRE, PARTICLES, CLOUDS, WEATHER, DEBUG);

    private static WorldPass[] order(WorldPass... passes) {
        var specs = new ArrayList<PassSpec>(passes.length);
        List<String> previous = List.of();
        for (WorldPass p : passes) {
            specs.add(new PassSpec(p.name(), previous));
            previous = List.of(p.name());
        }
        return PassDependencyCompiler.compile(specs).stream().map(WorldPass::valueOf).toArray(WorldPass[]::new);
    }

    public static void render(View view) {
        for (WorldPass p : FRONT) view.issue(p);
        // The active transparency chain may have changed in a listener.
        for (WorldPass p : view.separate() ? SEPARATE : MAIN) view.issue(p);
    }

    private WorldLayout() {}
}

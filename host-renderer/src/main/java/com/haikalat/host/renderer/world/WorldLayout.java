package com.haikalat.host.renderer.world;

import com.haikalat.host.renderer.graph.PassOrder;

import static com.haikalat.host.renderer.world.WorldPass.*;

public final class WorldLayout {
    public interface View {
        void issue(WorldPass pass);
        boolean separate();
    }

    private static final WorldPass[] FRONT = PassOrder.compile(
            PREPARE, SKY, VISIBILITY, BUILD, SOLID, MIPPED, CUTOUT, ENTITIES, BLOCK_ENTITIES, DAMAGE, OVERLAYS);
    private static final WorldPass[] MAIN = PassOrder.compile(
            SOLID_PARTICLES, TRANSLUCENT, FLUSH, TRIPWIRE, PARTICLES, CLOUDS, WEATHER, DEBUG);
    private static final WorldPass[] SEPARATE = PassOrder.compile(
            FLUSH, TRANSLUCENT, TRIPWIRE, PARTICLES, CLOUDS, WEATHER, DEBUG);

    public static void render(View view) {
        for (WorldPass p : FRONT) view.issue(p);
        // The active transparency chain may have changed in a listener.
        for (WorldPass p : view.separate() ? SEPARATE : MAIN) view.issue(p);
    }

    private WorldLayout() {}
}

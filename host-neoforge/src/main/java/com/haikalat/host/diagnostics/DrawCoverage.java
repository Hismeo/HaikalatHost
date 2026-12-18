package com.haikalat.host.diagnostics;

import java.util.IdentityHashMap;
import java.util.function.Consumer;

/** Counts routing choices on the render thread. Never retains an entity, a world or a renderer. */
public final class DrawCoverage {
    private static final class Counts {
        long handled, external;
    }

    public static final class Category {
        private final IdentityHashMap<Class<?>, Counts> types;

        private Category(boolean enabled) {
            types = enabled ? new IdentityHashMap<>() : null;
        }

        public void route(Class<?> type, boolean handled) {
            if (types == null) return;
            var count = types.computeIfAbsent(type, ignored -> new Counts());
            if (handled) count.handled++;
            else count.external++;
        }

        private void report(String category, Consumer<String> output) {
            if (types == null) return;
            types.forEach((type, n) -> output.accept(category + " type=" + type.getName()
                    + " handled=" + n.handled + " external=" + n.external));
            types.clear();
        }
    }

    public final Category entities, layers, blocks, particles, animation;

    public DrawCoverage(boolean enabled) {
        entities = new Category(enabled);
        animation = new Category(enabled);
        layers = new Category(enabled);
        blocks = new Category(enabled);
        particles = new Category(enabled);
    }

    public void finish(Consumer<String> output) {
        entities.report("entity", output);
        animation.report("animation", output);
        layers.report("layer", output);
        blocks.report("blockEntity", output);
        particles.report("particle", output);
    }
}

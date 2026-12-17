package com.haikalat.host.renderer.world;

import com.kaleblangley.haikalat.graph.compiler.PassDependencyCompiler;
import com.kaleblangley.haikalat.graph.compiler.PassDependencyCompiler.PassSpec;

import java.util.List;

/**
 * Core validates and orders the two target layouts once. These are CPU-side stages.
 * Only the owned GPU ranges within a stage may record into a shared command buffer.
 */
enum WorldPass {
    PREPARE, SKY, VISIBILITY, BUILD, SOLID, MIPPED, CUTOUT,
    ENTITIES, BLOCK_ENTITIES, DAMAGE, OVERLAYS,
    SOLID_PARTICLES, TRANSLUCENT, FLUSH, TRIPWIRE, PARTICLES, CLOUDS, WEATHER, DEBUG;

    interface View {
        void issue(WorldPass pass);
        boolean hasTransparencyChain();
    }

    private PassSpec first() { return new PassSpec(name(), List.of()); }
    private PassSpec after(WorldPass dependency) { return new PassSpec(name(), List.of(dependency.name())); }

    private static WorldPass[] compile(PassSpec... passes) {
        return PassDependencyCompiler.compile(List.of(passes)).stream().map(WorldPass::valueOf).toArray(WorldPass[]::new);
    }

    private static final WorldPass[] FRONT = compile(PREPARE.first(), SKY.after(PREPARE), VISIBILITY.after(SKY),
            BUILD.after(VISIBILITY), SOLID.after(BUILD), MIPPED.after(SOLID), CUTOUT.after(MIPPED),
            ENTITIES.after(CUTOUT), BLOCK_ENTITIES.after(ENTITIES), DAMAGE.after(BLOCK_ENTITIES),
            OVERLAYS.after(DAMAGE));

    // Fast/Fancy particles write into the main target before translucent geometry.
    private static final WorldPass[] MAIN = compile(SOLID_PARTICLES.first(), TRANSLUCENT.after(SOLID_PARTICLES),
            FLUSH.after(TRANSLUCENT), TRIPWIRE.after(FLUSH), PARTICLES.after(TRIPWIRE),
            CLOUDS.after(PARTICLES), WEATHER.after(CLOUDS), DEBUG.after(WEATHER));
    // Fabulous must finish the shared batches before copying depth into its separate targets.
    private static final WorldPass[] SEPARATE = compile(TRANSLUCENT.after(FLUSH), FLUSH.first(),
            TRIPWIRE.after(TRANSLUCENT), PARTICLES.after(TRIPWIRE), CLOUDS.after(PARTICLES),
            WEATHER.after(CLOUDS), DEBUG.after(WEATHER));

    static void render(View view) {
        for (var pass : FRONT) view.issue(pass);
        // A callback in the front half may have replaced the transparency chain.
        for (var pass : view.hasTransparencyChain() ? SEPARATE : MAIN) view.issue(pass);
    }
}

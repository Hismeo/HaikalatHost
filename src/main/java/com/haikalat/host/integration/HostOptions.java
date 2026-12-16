package com.haikalat.host.integration;

import com.haikalat.host.renderer.terrain.TerrainMode;
import net.neoforged.fml.ModList;

import java.util.List;
import java.util.Properties;
import java.util.function.Predicate;

/** Read once. A pack can remove the opt-in from its Java arguments to restore vanilla. */
public final class HostOptions {
    private static final List<String> RENDERER_REPLACEMENTS =
            List.of("sodium", "embeddium", "rubidium", "iris", "oculus", "vulkanmod");
    private static final Profile PROFILE = Profile.read(System.getProperties());
    public static final TerrainMode TERRAIN = PROFILE.terrain();
    public static final boolean TERRAIN_REQUESTED = TERRAIN != TerrainMode.VANILLA;
    public static final boolean EARLY_TERRAIN_FLUSH = PROFILE.earlyTerrainFlush();
    public static final boolean NVIDIA_SYNC_DEBUG = Boolean.getBoolean("haikalathost.nvidiaSyncDebug");
    public static final boolean TERRAIN_FACES = TERRAIN == TerrainMode.ORDERED && Boolean.getBoolean("haikalathost.terrainFaces");
    public static final boolean POST_GRAPH = Boolean.getBoolean("haikalathost.postGraph");
    public static final boolean ITEM_QUADS = Boolean.getBoolean("haikalathost.itemQuads");
    public static final boolean MODEL_PARTS = Boolean.getBoolean("haikalathost.modelParts");
    public static final boolean PARTICLE_QUADS = Boolean.getBoolean("haikalathost.particleQuads");
    public static final boolean ITEM_STREAM = ITEM_QUADS && Boolean.getBoolean("haikalathost.itemStream");
    public static final boolean CUBE_BATCH = MODEL_PARTS && Boolean.getBoolean("haikalathost.cubeBatch");
    public static final boolean PARTICLE_BATCH = PARTICLE_QUADS && Boolean.getBoolean("haikalathost.particleBatch");
    public static final boolean IMMEDIATE_SORT = Boolean.getBoolean("haikalathost.immediateSort");
    public static final boolean SCENE_COLORS = PROFILE.sceneColors();
    public static final boolean LINKED_SAMPLERS = PROFILE.linkedSamplers();
    public static final boolean DIAGNOSTICS = Boolean.getBoolean("haikalathost.diagnostics");
    public static final boolean TERRAIN_STATS = Boolean.getBoolean("haikalathost.terrainStats");
    public static final boolean SECTION_VISIBILITY = PROFILE.sectionVisibility();
    public static final int SECTION_BUDGET = sectionBudget(System.getProperty("haikalathost.sectionBudget", "0"));
    public static final int TERRAIN_ARENA_BYTES = terrainArenaBytes(
            TERRAIN, System.getProperty("haikalathost.terrainArenaMiB"));

    private HostOptions() {}

    /** One opt-in for the measured combination. Individual settings always take precedence. */
    record Profile(TerrainMode terrain, boolean earlyTerrainFlush, boolean sceneColors, boolean linkedSamplers,
                   boolean sectionVisibility) {
        static Profile read(Properties settings) {
            boolean optimized = Boolean.parseBoolean(settings.getProperty("haikalathost.optimized"));
            String enabled = Boolean.toString(optimized);
            return new Profile(
                    TerrainMode.parse(settings.getProperty("haikalathost.terrain", optimized ? "ordered" : "vanilla")),
                    Boolean.parseBoolean(settings.getProperty("haikalathost.earlyTerrainFlush", enabled)),
                    Boolean.parseBoolean(settings.getProperty("haikalathost.sceneColors", enabled)),
                    Boolean.parseBoolean(settings.getProperty("haikalathost.linkedSamplers", enabled)),
                    Boolean.parseBoolean(settings.getProperty("haikalathost.sectionVisibility", enabled)));
        }
    }

    static int sectionBudget(String value) {
        try {
            int limit = Integer.parseInt(value);
            return limit >= 1 && limit <= 128 ? limit : 0;
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    /** One fixed vertex mirror per world. Never grow it on the rendering thread under pressure. */
    static int terrainArenaBytes(TerrainMode mode, String value) {
        int fallback = mode.cutouts() ? 160 : 96;
        if (value == null) return fallback << 20;
        try {
            int mib = Integer.parseInt(value);
            return (mib >= 64 && mib <= 512 ? mib : fallback) << 20;
        } catch (NumberFormatException invalid) {
            return fallback << 20;
        }
    }

    public static boolean terrainEnabled() { return TERRAIN_REQUESTED && !incompatibleTerrainRenderer(); }

    /** Queried only once ItemRenderer is constructed, after mod discovery. */
    public static boolean itemStreamEnabled() {
        return ITEM_STREAM && !Compatibility.IMMEDIATELY_FAST;
    }

    public static boolean incompatibleTerrainRenderer() {
        return Compatibility.REPLACES_RENDERER;
    }

    static String rendererReplacement(Predicate<String> isLoaded) {
        for (String id : RENDERER_REPLACEMENTS) {
            if (isLoaded.test(id)) return id;
        }
        return null;
    }

    private static final class Compatibility {
        private static final boolean IMMEDIATELY_FAST = ModList.get().isLoaded("immediatelyfast");
        private static final boolean REPLACES_RENDERER = rendererReplacement(ModList.get()::isLoaded) != null;
    }
}

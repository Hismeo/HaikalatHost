package com.haikalat.host.integration;

import com.haikalat.host.renderer.terrain.TerrainMode;
import com.haikalat.host.renderer.terrain.ArenaLayout;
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
    public static final boolean WORLD_RENDERER = PROFILE.worldRenderer();
    public static final boolean DIRECT_UPLOAD = directUpload(TERRAIN, System.getProperties());
    public static final boolean VIRTUAL_OPAQUE = virtualOpaque(TERRAIN, System.getProperties());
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
    public static final ArenaLayout ARENA = arenaLayout(TERRAIN, System.getProperties());

    private HostOptions() {}

    // Both contracts are opt-in. Neither a preset nor a storage flag can take terrain ownership.
    static boolean directUpload(TerrainMode terrain, Properties settings) {
        return terrain != TerrainMode.VANILLA
                && Boolean.parseBoolean(settings.getProperty("haikalathost.experimental.virtualBuffers"))
                && Boolean.parseBoolean(settings.getProperty("haikalathost.experimental.directUpload"));
    }

    static boolean virtualOpaque(TerrainMode terrain, Properties settings) {
        return directUpload(terrain, settings) && terrain.cutouts()
                && Boolean.parseBoolean(settings.getProperty("haikalathost.experimental.virtualOpaque"));
    }

    /** One opt-in for the measured combination. Individual settings always take precedence. */
    record Profile(TerrainMode terrain, boolean worldRenderer, boolean earlyTerrainFlush, boolean sceneColors, boolean linkedSamplers,
                   boolean sectionVisibility) {
        static Profile read(Properties settings) {
            boolean optimized = Boolean.parseBoolean(settings.getProperty("haikalathost.optimized"));
            String enabled = Boolean.toString(optimized);
            boolean world = Boolean.parseBoolean(settings.getProperty("haikalathost.worldRenderer", enabled));
            TerrainMode terrain = TerrainMode.parse(settings.getProperty("haikalathost.terrain",
                    optimized || world ? "ordered" : "vanilla"));
            return new Profile(
                    terrain, world && terrain != TerrainMode.VANILLA,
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

    /** Direct uploads keep the fixed configuration unless the dynamic budget is enabled. */
    static int terrainArenaBytes(TerrainMode mode, String value) {
        return mib(value, 64, mode.cutouts() ? 160 : 96) << 20;
    }

    static ArenaLayout arenaLayout(TerrainMode mode, Properties settings) {
        String initial = settings.getProperty("haikalathost.terrainArenaMiB");
        if (mode == TerrainMode.VANILLA || !Boolean.parseBoolean(settings.getProperty("haikalathost.experimental.unifiedArena")))
            return ArenaLayout.fixed(terrainArenaBytes(mode, initial));
        int base = mib(initial, 8, mode.cutouts() ? 160 : 96);
        int max = mib(settings.getProperty("haikalathost.experimental.arenaMaxMiB"), base, base);
        int block = mib(settings.getProperty("haikalathost.experimental.arenaBlockMiB"), 8, 64);
        int layers = mode.translucent() ? 4 : mode.cutouts() ? 3 : 1;
        int preferred = switch (settings.getProperty("haikalathost.experimental.arenaAffinity", "")) {
            case "auto" -> ArenaLayout.ON_GROWTH;
            case "relocate" -> ArenaLayout.RELOCATE;
            case "solid" -> 0;
            case "cutout_mipped" -> 1;
            case "cutout" -> 2;
            case "translucent" -> 3;
            default -> ArenaLayout.FIRST_FIT;
        };
        if (max == base || preferred >= layers) preferred = ArenaLayout.FIRST_FIT;
        return new ArenaLayout(base << 20, max << 20, block << 20, layers, preferred);
    }

    private static int mib(String value, int minimum, int fallback) {
        if (value == null) return fallback;
        try {
            int mib = Integer.parseInt(value);
            return mib >= minimum && mib <= 512 ? mib : fallback;
        } catch (NumberFormatException invalid) {
            return fallback;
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

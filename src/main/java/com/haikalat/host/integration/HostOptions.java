package com.haikalat.host.integration;

import com.haikalat.host.renderer.terrain.TerrainMode;
import net.neoforged.fml.ModList;

import java.util.List;
import java.util.function.Predicate;

/** Read once. A pack can remove the opt-in from its Java arguments to restore vanilla. */
public final class HostOptions {
    private static final List<String> RENDERER_REPLACEMENTS =
            List.of("sodium", "embeddium", "rubidium", "iris", "oculus", "vulkanmod");
    public static final TerrainMode TERRAIN = TerrainMode.parse(System.getProperty("haikalathost.terrain", "vanilla"));
    public static final boolean TERRAIN_REQUESTED = TERRAIN != TerrainMode.VANILLA;
    public static final boolean POST_GRAPH = Boolean.getBoolean("haikalathost.postGraph");
    public static final boolean ITEM_QUADS = Boolean.getBoolean("haikalathost.itemQuads");
    public static final boolean MODEL_PARTS = Boolean.getBoolean("haikalathost.modelParts");
    public static final boolean PARTICLE_QUADS = Boolean.getBoolean("haikalathost.particleQuads");
    public static final boolean IMMEDIATE_SORT = Boolean.getBoolean("haikalathost.immediateSort");
    public static final boolean SCENE_COLORS = Boolean.getBoolean("haikalathost.sceneColors");
    public static final boolean LINKED_SAMPLERS = Boolean.getBoolean("haikalathost.linkedSamplers");
    public static final boolean DIAGNOSTICS = Boolean.getBoolean("haikalathost.diagnostics");
    public static final boolean TERRAIN_STATS = Boolean.getBoolean("haikalathost.terrainStats");
    public static final int SECTION_BUDGET = sectionBudget(System.getProperty("haikalathost.sectionBudget", "0"));

    private HostOptions() {}

    static int sectionBudget(String value) {
        try {
            int limit = Integer.parseInt(value);
            return limit >= 1 && limit <= 128 ? limit : 0;
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    public static boolean terrainEnabled() { return TERRAIN_REQUESTED && !incompatibleTerrainRenderer(); }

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
        private static final boolean REPLACES_RENDERER = rendererReplacement(ModList.get()::isLoaded) != null;
    }
}

package com.haikalat.host.integration;

import com.haikalat.host.renderer.terrain.ArenaLayout;
import com.haikalat.host.renderer.terrain.TerrainMode;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DirectUploadOptionsTest {
    @Test
    void layerExpansionNeedsBothFlagsAndACompatibleTerrainMode() {
        for (int mask = 0; mask < 8; mask++) {
            var settings = new Properties();
            if ((mask & 1) != 0) settings.setProperty("haikalathost.experimental.directUpload", "true");
            if ((mask & 2) != 0) settings.setProperty("haikalathost.experimental.virtualBuffers", "true");
            if ((mask & 4) != 0) settings.setProperty("haikalathost.experimental.virtualOpaque", "true");
            for (var mode : TerrainMode.values()) {
                assertEquals(mask == 7 && mode.cutouts(), HostOptions.virtualOpaque(mode, settings));
            }
        }
    }

    @Test
    void anExplicitGrowthCeilingOnlyAffectsTheUnifiedExperiment() {
        var p = new Properties();
        p.setProperty("haikalathost.experimental.arenaMaxMiB", "480");
        p.setProperty("haikalathost.experimental.arenaBlockMiB", "48");
        assertEquals(160 << 20, HostOptions.arenaLayout(TerrainMode.ORDERED, p).maximumBytes());
        p.setProperty("haikalathost.experimental.unifiedArena", "true");
        assertEquals(0, HostOptions.arenaLayout(TerrainMode.VANILLA, p).budgetLayers());
        var layout = HostOptions.arenaLayout(TerrainMode.ORDERED, p);
        assertEquals(160 << 20, layout.initialBytes());
        assertEquals(480 << 20, layout.maximumBytes());
        assertEquals(48 << 20, layout.growthBytes());
        assertEquals(4, layout.budgetLayers());
        assertEquals(3, HostOptions.arenaLayout(TerrainMode.OPAQUE, p).budgetLayers());
        for (String bad : new String[]{"513", "8", "-1", "unbounded", "0"}) {
            p.setProperty("haikalathost.experimental.arenaMaxMiB", bad);
            assertEquals(160 << 20, HostOptions.arenaLayout(TerrainMode.ORDERED, p).maximumBytes());
        }
    }

    @Test
    void affinityOnlySelectsParticipatingLayersWithExplicitGrowth() {
        var p = new Properties();
        String key = "haikalathost.experimental.arenaAffinity";
        p.setProperty("haikalathost.experimental.unifiedArena", "true");
        p.setProperty(key, "relocate");
        assertEquals(ArenaLayout.FIRST_FIT, HostOptions.arenaLayout(TerrainMode.ORDERED, p).preferredLayer());
        p.setProperty("haikalathost.experimental.arenaMaxMiB", "448");
        assertEquals(ArenaLayout.RELOCATE, HostOptions.arenaLayout(TerrainMode.ORDERED, p).preferredLayer());
        p.setProperty(key, "auto");
        assertEquals(ArenaLayout.ON_GROWTH, HostOptions.arenaLayout(TerrainMode.ORDERED, p).preferredLayer());
        p.setProperty(key, "cutout_mipped");
        assertEquals(1, HostOptions.arenaLayout(TerrainMode.OPAQUE, p).preferredLayer());
        assertEquals(ArenaLayout.FIRST_FIT, HostOptions.arenaLayout(TerrainMode.SOLID_MDI, p).preferredLayer());
        p.setProperty(key, "translucent");
        assertEquals(ArenaLayout.FIRST_FIT, HostOptions.arenaLayout(TerrainMode.OPAQUE, p).preferredLayer());
        assertEquals(3, HostOptions.arenaLayout(TerrainMode.ORDERED_CULL, p).preferredLayer());
        p.setProperty(key, "unknown");
        assertEquals(ArenaLayout.FIRST_FIT, HostOptions.arenaLayout(TerrainMode.ORDERED, p).preferredLayer());
    }

    @Test
    void requiresAnOwnedLayerAndBothExplicitOptIns() {
        for (int mask = 0; mask < 8; mask++) {
            var settings = new Properties();
            if ((mask & 1) != 0) settings.setProperty("haikalathost.experimental.directUpload", "true");
            if ((mask & 2) != 0) settings.setProperty("haikalathost.experimental.virtualBuffers", "true");
            if ((mask & 4) != 0) settings.setProperty("haikalathost.optimized", "true");
            var mode = HostOptions.Profile.read(settings).terrain();
            assertEquals(mask == 7, HostOptions.directUpload(mode, settings));
            assertEquals((mask & 3) == 3, HostOptions.directUpload(TerrainMode.SOLID_MDI, settings));
        }
    }
}

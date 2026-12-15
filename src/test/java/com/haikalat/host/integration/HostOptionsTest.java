package com.haikalat.host.integration;

import com.google.gson.JsonParser;
import com.haikalat.host.renderer.terrain.TerrainMode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class HostOptionsTest {
    @Test
    void optimizedProfileIsExplicitAndRespectsEveryOverride() {
        var settings = new Properties();
        var off = new HostOptions.Profile(TerrainMode.VANILLA, false, false, false);
        assertEquals(off, HostOptions.Profile.read(settings));
        settings.setProperty("haikalathost.terrain", "ordered");
        assertEquals(new HostOptions.Profile(TerrainMode.ORDERED, false, false, false), HostOptions.Profile.read(settings));
        settings.clear();
        settings.setProperty("haikalathost.optimized", "true");
        assertEquals(new HostOptions.Profile(TerrainMode.ORDERED, true, true, true), HostOptions.Profile.read(settings));
        settings.setProperty("haikalathost.earlyTerrainFlush", "false");
        settings.setProperty("haikalathost.sceneColors", "false");
        settings.setProperty("haikalathost.terrain", "solid-direct");
        assertEquals(new HostOptions.Profile(TerrainMode.SOLID_DIRECT, false, false, true), HostOptions.Profile.read(settings));
        settings.setProperty("haikalathost.linkedSamplers", "false");
        settings.setProperty("haikalathost.terrain", "unknown");
        assertEquals(off, HostOptions.Profile.read(settings));
    }

    @Test
    void unconfiguredPluginNeverClaimsAnUnclassifiedOrImplicitStage() throws IOException {
        var plugin = new HostMixinPlugin();
        // Before a loading list is available the same decision must hold as with no opt-in.
        try (var input = getClass().getResourceAsStream("/haikalathost.mixins.json")) {
            assertNotNull(input);
            var config = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
            var mixins = config.getAsJsonArray("client");
            assertFalse(mixins.isEmpty());
            for (var mixin : mixins) {
                String name = config.get("package").getAsString() + "." + mixin.getAsString();
                assertFalse(plugin.shouldApplyMixin("minecraft", name), name);
            }
        }
        assertThrows(IllegalArgumentException.class, () -> plugin.shouldApplyMixin("minecraft", "UnclassifiedMixin"));
    }

    @Test
    void replacementRenderersWinBeforeHooksAreAppliedButOrdinaryAddonsDoNot() {
        for (String renderer : List.of("sodium", "embeddium", "rubidium", "iris", "oculus", "vulkanmod")) {
            assertEquals(renderer, HostOptions.rendererReplacement(renderer::equals));
        }
        assertNull(HostOptions.rendererReplacement("immediatelyfast"::equals));
        assertNull(HostOptions.rendererReplacement("neoforge"::equals));
    }

    @Test
    void quotaIsDecimalBoundedAndFailClosed() {
        assertEquals(1, HostOptions.sectionBudget("1"));
        assertEquals(12, HostOptions.sectionBudget("012"));
        assertEquals(128, HostOptions.sectionBudget("128"));
        for (String invalid : List.of("", "-1", "0", "129", "0x10", "12.5", "NaN", "2147483648")) {
            assertEquals(0, HostOptions.sectionBudget(invalid), invalid);
        }
    }
}

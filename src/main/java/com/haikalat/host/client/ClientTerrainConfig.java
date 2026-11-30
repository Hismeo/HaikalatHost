package com.haikalat.host.client;

import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;

/** Restart-only options: in-flight terrain plans and already linked shaders cannot be toggled. */
public final class ClientTerrainConfig {
    private static final ModConfigSpec SPEC;
    private static final ModConfigSpec.BooleanValue SHARED_LAYOUT;
    private static final ModConfigSpec.BooleanValue MULTI_DRAW;
    private static final ModConfigSpec.BooleanValue INSTANCES;
    private static final ModConfigSpec.BooleanValue LAYER_LISTS;
    private static final ModConfigSpec.BooleanValue DIRECT_UPLOAD;
    private static final ModConfigSpec.BooleanValue SOURCE_REUSE;

    private static volatile Options current = resolve(true, true, true, true, true, true);

    static {
        var builder = new ModConfigSpec.Builder();
        builder.translation("haikalathost.configuration.terrain").push("terrain");
        SHARED_LAYOUT = builder.comment("Use a shared vertex layout for compatible section draws.")
                .translation("haikalathost.configuration.sharedLayout").gameRestart().define("sharedLayout", true);
        MULTI_DRAW = builder.comment("Batch compatible terrain draws; requires sharedLayout. Uses extra GPU cache memory.")
                .translation("haikalathost.configuration.multiDraw").gameRestart().define("multiDraw", true);
        INSTANCES = builder.comment("Draw certain byte-identical opaque meshes as instances; requires multiDraw.")
                .translation("haikalathost.configuration.instances").gameRestart().define("instances", true);
        LAYER_LISTS = builder.comment("Filter the original visible section order by nonempty block layers.")
                .translation("haikalathost.configuration.layerLists").gameRestart().define("layerLists", true);
        DIRECT_UPLOAD = builder.comment("Skip the temporary VAO bind for updates to initialized stock terrain layouts.")
                .translation("haikalathost.configuration.directUpload").gameRestart().define("directUpload", true);
        SOURCE_REUSE = builder.comment("Reuse verified stock terrain upload storage and avoid redundant size readbacks; requires multiDraw.")
                .translation("haikalathost.configuration.sourceReuse").gameRestart().define("sourceReuse", true);
        SPEC = builder.pop().build();
    }

    private ClientTerrainConfig() {}

    public static void register(ModContainer container, IEventBus modBus) {
        modBus.addListener(ClientTerrainConfig::load);
        container.registerConfig(ModConfig.Type.CLIENT, SPEC);
    }

    private static void load(ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() != SPEC) return;
        current = resolve(SHARED_LAYOUT.get(), MULTI_DRAW.get(), INSTANCES.get(), LAYER_LISTS.get(),
                DIRECT_UPLOAD.get(), SOURCE_REUSE.get());
        LogUtils.getLogger().info("Haikalat Host terrain: shared layout={}, multi-draw={}, instances={}, layer lists={}, direct upload={}, source reuse={}",
                current.sharedLayout(), current.multiDraw(), current.instances(), current.layerLists(),
                current.directUpload(), current.sourceReuse());
    }

    private static Options resolve(boolean shared, boolean multiDraw, boolean instances, boolean layerLists,
                                   boolean directUpload, boolean sourceReuse) {
        boolean layoutEnabled = property("sharedTerrainLayout", shared);
        boolean multiDrawEnabled = layoutEnabled && property("terrainMultiDraw", multiDraw);
        return new Options(layoutEnabled, multiDrawEnabled, multiDrawEnabled && property("terrainInstances", instances),
                property("terrainLayerLists", layerLists), layoutEnabled && property("terrainDirectUpload", directUpload),
                multiDrawEnabled && property("terrainSourceReuse", sourceReuse));
    }

    private static boolean property(String name, boolean configured) {
        return Boolean.parseBoolean(System.getProperty("haikalathost." + name, Boolean.toString(configured)));
    }

    public static Options options() { return current; }

    public record Options(boolean sharedLayout, boolean multiDraw, boolean instances, boolean layerLists,
                          boolean directUpload, boolean sourceReuse) {}
}

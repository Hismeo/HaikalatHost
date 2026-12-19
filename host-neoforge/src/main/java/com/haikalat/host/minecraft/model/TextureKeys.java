package com.haikalat.host.minecraft.model;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;

/** One namespace per resource generation. Key zero is reserved for untextured geometry. */
public final class TextureKeys {
    public static final int LIGHTMAP = -1;

    private final Object2IntOpenHashMap<ResourceLocation> keys = new Object2IntOpenHashMap<>();
    private final ArrayList<ResourceLocation> locations = new ArrayList<>();

    public int key(ResourceLocation location) {
        int known = keys.getInt(location);
        if (known != 0) return known;
        locations.add(location);
        int key = locations.size();
        keys.put(location, key);
        return key;
    }

    public ResourceLocation location(int key) { return locations.get(key - 1); }
}

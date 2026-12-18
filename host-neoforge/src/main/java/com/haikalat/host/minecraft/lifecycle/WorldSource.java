package com.haikalat.host.minecraft.lifecycle;

/** The same level-scoped owner serves the normal frame and external world views. */
public interface WorldSource {
    WorldRuntime host$world();
}

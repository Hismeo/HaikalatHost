package com.haikalat.host.minecraft.access;

import net.neoforged.neoforge.client.gui.GuiLayerManager.NamedLayer;

import java.util.List;

public interface LayerAccess {
    List<NamedLayer> host$layers();
}

package com.haikalat.host.mixin.frame;

import com.haikalat.host.minecraft.access.LayerAccess;
import net.neoforged.neoforge.client.gui.GuiLayerManager.NamedLayer;
import net.neoforged.neoforge.client.gui.GuiLayerManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(value = GuiLayerManager.class, priority = 300, remap = false)
public interface LayerAccessMixin extends LayerAccess {
    @Override @Accessor("layers") List<NamedLayer> host$layers();
}

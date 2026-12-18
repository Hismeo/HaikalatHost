package com.haikalat.host.mixin.frame;

import com.haikalat.host.minecraft.access.HudAccess;
import net.minecraft.client.gui.Gui;
import net.neoforged.neoforge.client.gui.GuiLayerManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = Gui.class, priority = 300)
public interface HudAccessMixin extends HudAccess {
    @Override @Accessor("layerManager") GuiLayerManager host$manager();
}

package com.haikalat.host.minecraft.access;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

public interface HandAccess {
    ItemStack host$main();
    ItemStack host$off();
    float host$mainHeight();
    float host$offHeight();
    float host$previousMain();
    float host$previousOff();
    void host$arm(AbstractClientPlayer player, float partial, float pitch, InteractionHand hand,
                  float swing, ItemStack item, float equip, PoseStack pose, MultiBufferSource buffers, int light);
}

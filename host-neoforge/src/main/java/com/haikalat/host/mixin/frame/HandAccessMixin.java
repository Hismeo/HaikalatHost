package com.haikalat.host.mixin.frame;

import com.haikalat.host.minecraft.access.HandAccess;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = ItemInHandRenderer.class, priority = 300)
public interface HandAccessMixin extends HandAccess {
    @Override @Accessor("mainHandItem") ItemStack host$main();
    @Override @Accessor("offHandItem") ItemStack host$off();
    @Override @Accessor("mainHandHeight") float host$mainHeight();
    @Override @Accessor("offHandHeight") float host$offHeight();
    @Override @Accessor("oMainHandHeight") float host$previousMain();
    @Override @Accessor("oOffHandHeight") float host$previousOff();
    @Override @Invoker("renderArmWithItem")
    void host$arm(AbstractClientPlayer player, float partial, float pitch, InteractionHand hand,
                  float swing, ItemStack item, float equip, PoseStack pose, MultiBufferSource buffers, int light);
}

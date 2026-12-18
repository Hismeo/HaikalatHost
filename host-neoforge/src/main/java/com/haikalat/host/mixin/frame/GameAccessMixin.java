package com.haikalat.host.mixin.frame;

import com.haikalat.host.minecraft.access.GameAccess;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = GameRenderer.class, priority = 300)
public interface GameAccessMixin extends GameAccess {
    @Override @Accessor("lastActiveTime") long host$lastActive();
    @Override @Accessor("lastActiveTime") void host$lastActive(long time);
    @Override @Accessor("renderDistance") void host$distance(float distance);
    @Override @Accessor("confusionAnimationTick") int host$confusionTick();
    @Override @Accessor("renderHand") boolean host$renderHand();
    @Override @Accessor("effectActive") boolean host$effectActive();
    @Override @Invoker("getFov") double host$fov(Camera camera, float partial, boolean world);
    @Override @Invoker("shouldRenderBlockOutline") boolean host$outline();
    @Override @Invoker("bobHurt") void host$hurt(PoseStack pose, float partial);
    @Override @Invoker("bobView") void host$bob(PoseStack pose, float partial);
    @Override @Invoker("tryTakeScreenshotIfNeeded") void host$screenshot();
    @Override @Invoker("renderConfusionOverlay") void host$confusion(GuiGraphics graphics, float intensity);
    @Override @Invoker("renderItemActivationAnimation") void host$activation(GuiGraphics graphics, float partial);
}

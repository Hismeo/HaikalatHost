package com.haikalat.host.mixin.frame;

import com.haikalat.host.minecraft.frame.GuiAccess;
import com.haikalat.host.minecraft.frame.GuiLayout;
import com.haikalat.host.minecraft.frame.GuiTiles;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(value = GuiGraphics.class, priority = 300)
abstract class GuiGraphicsMixin implements GuiAccess {
    @Unique private GuiLayout host$layout;

    @Override public void host$layout(GuiLayout value) { host$layout = value; }

    @WrapOperation(method = {"drawCenteredString(Lnet/minecraft/client/gui/Font;Ljava/lang/String;III)V",
            "renderItemDecorations(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Font;width(Ljava/lang/String;)I"), require = 0)
    private int host$measure(Font font, String text, Operation<Integer> original) {
        Integer width = host$layout == null ? null : host$layout.width(font, text);
        return width != null ? width : original.call(font, text);
    }

    @WrapOperation(method = "drawWordWrap", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/Font;split(Lnet/minecraft/network/chat/FormattedText;I)Ljava/util/List;"), require = 0)
    private List<FormattedCharSequence> host$wrap(Font font, FormattedText text, int width,
                                                    Operation<List<FormattedCharSequence>> original) {
        var lines = host$layout == null ? null : host$layout.wrap(font, text, width);
        return lines != null ? lines : original.call(font, text, width);
    }

    @Inject(method = "blitTiledSprite", at = @At("HEAD"), cancellable = true, require = 0)
    private void host$tiles(TextureAtlasSprite sprite, int x, int y, int z, int width, int height,
                            int u, int v, int tw, int th, int sw, int sh, CallbackInfo ci) {
        if (host$layout != null && GuiTiles.draw((GuiGraphics)(Object)this, sprite, x, y, z,
                width, height, u, v, tw, th, sw, sh)) ci.cancel();
    }
}

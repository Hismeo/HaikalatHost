package com.haikalat.host.minecraft.frame;

/** Only a GuiGraphics created and currently owned by the frame drawer receives a layout. */
public interface GuiAccess {
    void host$layout(GuiLayout layout);
}

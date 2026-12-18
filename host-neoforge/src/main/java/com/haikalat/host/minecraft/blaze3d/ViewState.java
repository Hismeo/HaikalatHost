package com.haikalat.host.minecraft.blaze3d;

import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;

/** Only the shared buffer and extension draws need the game model-view stack. */
public final class ViewState {
    private final NativeTargets targets;
    private boolean pushed;

    public ViewState(NativeTargets targets) { this.targets = targets; }

    public static int prepare(LightTexture light, long time, float tick) {
        RenderSystem.setShaderGameTime(time, tick);
        RenderSystem.setShader(GameRenderer::getPositionShader);
        light.turnOnLightLayer();
        int texture = RenderSystem.getShaderTexture(2);
        light.turnOffLightLayer();
        return texture;
    }

    public void entities(Matrix4f view, boolean dark) {
        if (dark) Lighting.setupNetherLevel(); else Lighting.setupLevel();
        RenderSystem.getModelViewStack().pushMatrix().mul(view);
        pushed = true;
        RenderSystem.applyModelViewMatrix();
    }

    public void weather(boolean separate, boolean active) {
        if (separate) targets.bind(active ? Slot.WEATHER : Slot.MAIN);
        else RenderSystem.depthMask(!active);
    }

    public void finish() {
        if (pushed) {
            RenderSystem.getModelViewStack().popMatrix();
            pushed = false;
            RenderSystem.applyModelViewMatrix();
        }
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.setShaderColor(1, 1, 1, 1);
        RenderSystem.setShaderFogStart(Float.MAX_VALUE);
        targets.bind(Slot.MAIN);
    }
}

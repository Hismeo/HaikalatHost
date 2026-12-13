package com.haikalat.host.renderer.entity;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.joml.Vector3f;

import java.util.Arrays;

/** Observes the flat-lighting overload at the stock baked item quad boundary. */
public final class ItemQuadInputs {
    public interface Target {
        void haikalatHost$offerItem(ItemQuadInputs inputs);
        Vector3f haikalatHost$takeNormal(float[] brightness, int[] light);
    }

    private final float[] brightness = new float[4];
    private final int[] light = new int[4];
    private final Vector3f normal = new Vector3f();
    private boolean inUse;

    /** Only the exact overload invocation using both of our inputs can consume this destination. */
    public Vector3f normalFor(float[] brightness, int[] light) {
        return inUse && this.brightness == brightness && this.light == light ? normal : null;
    }

    public boolean emit(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad,
                        float red, float green, float blue, float alpha, int packedLight, int packedOverlay,
                        boolean readExistingColor) {
        if (!RenderSystem.isOnRenderThread() || inUse || consumer.getClass() != BufferBuilder.class
                || quad.getClass() != BakedQuad.class || !(consumer instanceof Target target)) return false;
        inUse = true;
        try {
            Arrays.fill(brightness, 1.0F);
            Arrays.fill(light, packedLight);
            target.haikalatHost$offerItem(this);
            consumer.putBulkData(pose, quad, brightness, red, green, blue, alpha, light, packedOverlay, readExistingColor);
            return true;
        } finally {
            target.haikalatHost$offerItem(null);
            inUse = false;
        }
    }
}

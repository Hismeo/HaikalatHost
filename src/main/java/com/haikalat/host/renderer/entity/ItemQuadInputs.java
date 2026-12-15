package com.haikalat.host.renderer.entity;

import com.haikalat.host.integration.HostOptions;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.joml.Vector3f;

import java.nio.ByteOrder;
import java.util.Arrays;

/** Observes the flat-lighting overload at the stock baked item quad boundary. */
public final class ItemQuadInputs {
    private static final boolean STREAM = HostOptions.itemStreamEnabled()
            && ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    public interface Target {
        void haikalatHost$offerItem(ItemQuadInputs inputs);
        Vector3f haikalatHost$takeNormal(float[] brightness, int[] light);
    }

    private final float[] brightness = new float[4];
    private final int[] light = new int[4];
    private final Vector3f normal = new Vector3f();
    private final Vector3f position = new Vector3f();
    private final ItemVertexViews views = STREAM ? new ItemVertexViews() : null;
    private boolean reported;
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
            if (STREAM && readExistingColor && DefaultVertexFormat.BLOCK.getVertexSize() == 32) {
                int[] vertices = quad.getVertices();
                if (vertices.length == 32) {
                    views.load(vertices);
                    emitFlat(consumer, pose, quad, red, green, blue, alpha, packedLight, packedOverlay);
                    return true;
                }
            }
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

    private void emitFlat(VertexConsumer sink, PoseStack.Pose pose, BakedQuad quad, float red, float green,
                          float blue, float alpha, int light, int overlay) {
        var face = quad.getDirection().getNormal();
        var matrix = pose.pose();
        pose.transformNormal(face.getX(), face.getY(), face.getZ(), normal);
        int white = ItemVertexViews.tint(-1, red, green, blue, alpha);
        for (int i = 0; i < 4; i++) {
            // Preserve the preceding normal when a subsequent baked normal is zero.
            var vertex = views.record(i);
            float x = vertex.getFloat(0), y = vertex.getFloat(4), z = vertex.getFloat(8);
            int color = vertex.getInt(12);
            int tint = color == -1 ? white : ItemVertexViews.tint(color, red, green, blue, alpha);
            int baked = sink.applyBakedLighting(light, vertex);
            float u = vertex.getFloat(16), v = vertex.getFloat(20);
            matrix.transformPosition(x, y, z, position);
            sink.applyBakedNormals(normal, vertex, pose.normal());
            sink.addVertex(position.x, position.y, position.z, tint, u, v, overlay, baked, normal.x, normal.y, normal.z);
        }
        if (HostOptions.DIAGNOSTICS && !reported) {
            reported = true;
            LogUtils.getLogger().info("Haikalat flat item quad stream active");
        }
    }
}

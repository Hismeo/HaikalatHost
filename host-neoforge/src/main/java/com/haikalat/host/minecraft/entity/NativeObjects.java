package com.haikalat.host.minecraft.entity;

import com.haikalat.host.renderer.api.input.EntityBatch.Motion;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexMultiConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Immediate custom renderers only. Calls are bracketed by the renderer's external barrier. */
final class NativeObjects {
    private final PoseStack pose = new PoseStack();
    private final Matrix4f transform = new Matrix4f();

    private void reset(Matrix4fc matrix) {
        if (!pose.clear()) throw new IllegalStateException("Unbalanced native object pose");
        pose.setIdentity();
        pose.mulPose(transform.set(matrix));
    }

    static <T extends Entity> void entity(EntityRenderer<T> renderer, T entity, float yaw, float partial,
                                         PoseStack pose, MultiBufferSource output, int light) {
        renderer.render(entity, yaw, partial, pose, output, light);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    void layer(RenderLayer layer, LivingEntity entity, Motion motion, Matrix4fc matrix, MultiBufferSource output, int light) {
        reset(matrix);
        layer.render(pose, output, light, entity, motion.walk, motion.stride, motion.tick, motion.bob, motion.head, motion.pitch);
        if (!pose.clear()) throw new IllegalStateException("Unbalanced layer " + layer.getClass());
    }

    static void item(Minecraft game, ItemStack item, BakedModel model, PoseStack pose, MultiBufferSource output, int light) {
        game.getItemRenderer().render(item, ItemDisplayContext.FIXED, false, pose, output,
                light, OverlayTexture.NO_OVERLAY, model);
        if (!pose.clear()) throw new IllegalStateException("Unbalanced item renderer");
    }

    private MultiBufferSource output(RenderBuffers buffers, Matrix4fc matrix, int damage) {
        reset(matrix);
        var normal = buffers.bufferSource();
        if (damage < 0) return normal;
        var source = buffers.crumblingBufferSource().getBuffer(ModelBakery.DESTROY_TYPES.get(damage));
        var decal = new SheetedDecalTextureGenerator(source, pose.last(), 1);
        return type -> type.affectsCrumbling() ? VertexMultiConsumer.create(decal, normal.getBuffer(type)) : normal.getBuffer(type);
    }

    void block(BlockEntityRenderer<BlockEntity> renderer, BlockEntity block, float tick, RenderBuffers buffers,
               Matrix4fc matrix, int damage, int light) {
        var output = output(buffers, matrix, damage);
        renderer.render(block, tick, pose, output, light, OverlayTexture.NO_OVERLAY);
        if (!pose.clear()) throw new IllegalStateException("Unbalanced block entity pose");
    }

    void campfire(Minecraft game, ItemStack item, BakedModel model, RenderBuffers buffers,
                  Matrix4fc base, Matrix4fc matrix, int damage, int light) {
        var output = output(buffers, base, damage);
        reset(matrix);
        item(game, item, model, pose, output, light);
    }
}

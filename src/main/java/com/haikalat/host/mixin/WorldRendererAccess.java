package com.haikalat.host.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Set;
import java.util.SortedSet;

/** The host owns pass order. Invoke the installed renderer for its private compatibility operations. */
@Mixin(LevelRenderer.class)
public interface WorldRendererAccess {
    @Accessor("level") ClientLevel haikalatHost$level();
    @Accessor("viewArea") ViewArea haikalatHost$viewArea();
    @Accessor("entityRenderDispatcher") EntityRenderDispatcher haikalatHost$entities();
    @Accessor("blockEntityRenderDispatcher") BlockEntityRenderDispatcher haikalatHost$blockEntities();
    @Accessor("renderBuffers") RenderBuffers haikalatHost$buffers();
    @Accessor("captureFrustum") boolean haikalatHost$captureRequested();
    @Accessor("captureFrustum") void haikalatHost$setCaptureRequested(boolean requested);
    @Accessor("capturedFrustum") Frustum haikalatHost$capturedFrustum();
    @Accessor("frustumPos") Vector3d haikalatHost$frustumPos();
    @Invoker("captureFrustum") void haikalatHost$capture(Matrix4f view, Matrix4f projection,
                                                       double x, double y, double z, Frustum frustum);
    @Invoker("setupRender") void haikalatHost$setup(Camera camera, Frustum frustum, boolean captured, boolean spectator);
    @Invoker("compileSections") void haikalatHost$compile(Camera camera);
    @Invoker("renderSectionLayer") void haikalatHost$layer(RenderType type, double x, double y, double z,
                                                         Matrix4f view, Matrix4f projection);

    @Accessor("renderedEntities") void haikalatHost$setRendered(int count);
    @Accessor("culledEntities") void haikalatHost$setCulled(int count);
    @Invoker("renderEntity") void haikalatHost$entity(Entity entity, double x, double y, double z, float partialTick,
                                                    PoseStack poses, MultiBufferSource output);
    @Accessor("globalBlockEntities") Set<BlockEntity> haikalatHost$globalEntities();
    @Accessor("destructionProgress") Long2ObjectMap<SortedSet<BlockDestructionProgress>> haikalatHost$damage();
    @Accessor("outlineEffectRequested") boolean haikalatHost$outlineRequested();
    @Accessor("outlineEffectRequested") void haikalatHost$setOutlineRequested(boolean requested);
    @Accessor("entityEffect") PostChain haikalatHost$entityEffect();
    @Invoker("checkPoseStack") void haikalatHost$checkPoses(PoseStack poses);
    @Invoker("renderHitOutline") void haikalatHost$hit(PoseStack poses, VertexConsumer vertices, Entity entity,
                                                      double x, double y, double z, BlockPos pos, BlockState state);

    @Accessor("transparencyChain") PostChain haikalatHost$transparency();
    @Invoker("renderSnowAndRain") void haikalatHost$weather(LightTexture light, float partialTick,
                                                           double x, double y, double z);
    @Invoker("renderWorldBorder") void haikalatHost$border(Camera camera);
    @Invoker("renderDebug") void haikalatHost$debug(PoseStack poses, MultiBufferSource output, Camera camera);
}

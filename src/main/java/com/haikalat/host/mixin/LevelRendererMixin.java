package com.haikalat.host.mixin;

import com.haikalat.host.frontend.scene.SectionAccess;
import com.haikalat.host.integration.ClientRenderRuntime;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin implements ClientRenderRuntime.Access {
    @Shadow @Final private Minecraft minecraft;
    @Unique private final ClientRenderRuntime haikalatHost$runtime = new ClientRenderRuntime();

    @Override public ClientRenderRuntime haikalatHost$runtime() { return haikalatHost$runtime; }

    @WrapMethod(method = "renderLevel")
    private void haikalatHost$view(DeltaTracker time, boolean outline, Camera camera, GameRenderer game,
                                   LightTexture light, Matrix4f view, Matrix4f projection, Operation<Void> original) {
        haikalatHost$runtime.renderView(minecraft, camera, view, projection,
                () -> original.call(time, outline, camera, game, light, view, projection));
    }

    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lnet/neoforged/neoforge/client/ClientHooks;dispatchRenderStage(Lnet/neoforged/neoforge/client/event/RenderLevelStageEvent$Stage;Lnet/minecraft/client/renderer/LevelRenderer;Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;ILnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;)V"))
    private void haikalatHost$stage(RenderLevelStageEvent.Stage stage, LevelRenderer level, PoseStack stack,
                                    Matrix4f view, Matrix4f projection, int ticks, Camera camera, Frustum frustum,
                                    Operation<Void> original) {
        haikalatHost$runtime.external(() -> original.call(stage, level, stack, view, projection, ticks, camera, frustum));
    }

    @WrapOperation(method = "renderSectionLayer", at = @At(value = "INVOKE", target =
            "Lnet/neoforged/neoforge/client/ClientHooks;dispatchRenderStage(Lnet/minecraft/client/renderer/RenderType;Lnet/minecraft/client/renderer/LevelRenderer;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;ILnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;)V"))
    private void haikalatHost$terrainStage(RenderType type, LevelRenderer level, Matrix4f view, Matrix4f projection,
                                           int ticks, Camera camera, Frustum frustum, Operation<Void> original) {
        haikalatHost$runtime.external(() -> original.call(type, level, view, projection, ticks, camera, frustum));
    }

    // The earlier iterator() in the same method schedules vanilla translucent re-sorts.
    // It is also an ObjectListIterator, but traverses forward and must never be wrapped.
    @ModifyExpressionValue(method = "renderSectionLayer", at = @At(value = "INVOKE", target =
            "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;listIterator(I)Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"))
    private ObjectListIterator<RenderSection> haikalatHost$terrainIterator(ObjectListIterator<RenderSection> sections,
            @Local(argsOnly = true) RenderType type, @Local(argsOnly = true, ordinal = 0) double x,
            @Local(argsOnly = true, ordinal = 1) double y, @Local(argsOnly = true, ordinal = 2) double z) {
        return haikalatHost$runtime.terrainIterator(minecraft, type, sections, x, y, z);
    }

    @Inject(method = "renderSectionLayer", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/renderer/ShaderInstance;apply()V"))
    private void haikalatHost$emptyTripwire(CallbackInfo ci, @Local(argsOnly = true) RenderType type,
                                            @Local ObjectListIterator<RenderSection> sections) {
        if (type == RenderType.tripwire()) haikalatHost$runtime.skipEmptyTripwire(sections);
    }

    @WrapOperation(method = "compileSections", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/SectionPos;of(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/SectionPos;"))
    private SectionPos haikalatHost$sectionCoordinates(BlockPos origin, Operation<SectionPos> original,
                                                       @Local RenderSection section) {
        if (section.getClass() == RenderSection.class && section instanceof SectionAccess coordinates) {
            return coordinates.haikalatHost$coordinates(origin);
        }
        return original.call(origin);
    }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void haikalatHost$world(ClientLevel level, CallbackInfo ci) { haikalatHost$runtime.changeWorld(level); }

    @Inject(method = "onResourceManagerReload", at = @At("HEAD"))
    private void haikalatHost$reload(CallbackInfo ci) { haikalatHost$runtime.reload(); }

    @Inject(method = "close", at = @At("HEAD"))
    private void haikalatHost$close(CallbackInfo ci) { haikalatHost$runtime.close(); }
}

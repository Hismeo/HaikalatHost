package com.haikalat.host.mixin;

import com.haikalat.host.frontend.scene.SectionAccess;
import com.haikalat.host.integration.ClientRenderRuntime;
import com.haikalat.host.integration.HostOptions;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReceiver;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Installed only for the layer-only configuration. A world owner leaves the original layer intact. */
@Mixin(LevelRenderer.class)
abstract class LayerIteratorMixin implements ClientRenderRuntime.Access {
    @Shadow @Final private Minecraft minecraft;
    @Shadow private SectionRenderDispatcher sectionRenderDispatcher;

    // Only the async schedule loop uses java.util.List.iterator. The preceding
    // visible-section traversal uses fastutil's ObjectArrayList.iterator.
    @ModifyReceiver(method = "compileSections", at = @At(value = "INVOKE",
            target = "Ljava/util/List;iterator()Ljava/util/Iterator;"))
    private List<RenderSection> haikalatHost$selectSections(List<RenderSection> async) {
        if (HostOptions.SECTION_BUDGET > 0) haikalatHost$runtime().selectSections(sectionRenderDispatcher, async);
        return async;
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

    // The earlier iterator() in the same method schedules vanilla translucent re-sorts.
    // It is also an ObjectListIterator, but traverses forward and must never be wrapped.
    @ModifyExpressionValue(method = "renderSectionLayer", at = @At(value = "INVOKE", target =
            "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;listIterator(I)Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"))
    private ObjectListIterator<RenderSection> haikalatHost$terrainIterator(ObjectListIterator<RenderSection> sections,
            @Local(argsOnly = true) RenderType type, @Local(argsOnly = true, ordinal = 0) double x,
            @Local(argsOnly = true, ordinal = 1) double y, @Local(argsOnly = true, ordinal = 2) double z) {
        return haikalatHost$runtime().terrainIterator(minecraft, type, sections, x, y, z);
    }

    @Inject(method = "renderSectionLayer", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/renderer/ShaderInstance;apply()V"))
    private void haikalatHost$emptyTripwire(CallbackInfo ci, @Local(argsOnly = true) RenderType type,
                                            @Local ObjectListIterator<RenderSection> sections) {
        if (type == RenderType.tripwire()) haikalatHost$runtime().skipEmptyTripwire(sections);
    }
}

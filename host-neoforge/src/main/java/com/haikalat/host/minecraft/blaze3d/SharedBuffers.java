package com.haikalat.host.minecraft.blaze3d;

import com.haikalat.host.renderer.api.event.StageHooks.Batch;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.world.inventory.InventoryMenu;

/** An extension may append to a shared material many stages before its actual draw. */
public final class SharedBuffers {
    private final RenderBuffers buffers;
    public SharedBuffers(RenderBuffers buffers) { this.buffers=buffers; }

    /** The lists are also the exact order in which the native builders are ended.
     * Resolve them only when an object or listener actually has data. */
    private static final class Types {
        private static final RenderType[] ENTITY={
                RenderType.entitySolid(InventoryMenu.BLOCK_ATLAS),
                RenderType.entityCutout(InventoryMenu.BLOCK_ATLAS),
                RenderType.entityCutoutNoCull(InventoryMenu.BLOCK_ATLAS),
                RenderType.entitySmoothCutout(InventoryMenu.BLOCK_ATLAS)};
        private static final RenderType[] BLOCK={
                RenderType.solid(),RenderType.endPortal(),RenderType.endGateway(),Sheets.solidBlockSheet(),
                Sheets.cutoutBlockSheet(),Sheets.bedSheet(),Sheets.shulkerBoxSheet(),Sheets.signSheet(),
                Sheets.hangingSignSheet(),Sheets.chestSheet()};
        private static final RenderType[] OVERLAY={
                Sheets.translucentCullBlockSheet(),Sheets.bannerSheet(),Sheets.shieldSheet(),
                RenderType.armorEntityGlint(),RenderType.glint(),RenderType.glintTranslucent(),
                RenderType.entityGlint(),RenderType.entityGlintDirect(),RenderType.waterMask()};
    }

    /** A fixed material opened earlier in the frame does not force a barrier until
     * its own flush point. Always inspect live builders, including the last shared one. */
    public boolean empty(Batch batch) {
        if (buffers.getClass()!=RenderBuffers.class) return false;
        var source=buffers.bufferSource();
        //TODO 别人继承怎么办呢
        if (source.getClass()!=MultiBufferSource.BufferSource.class) return false;
        if (batch!=Batch.BLOCK_ENTITIES && source.lastSharedType!=null) return false;
        boolean none=source.startedBuilders.isEmpty();
        return switch (batch) {
            case ENTITIES -> none || !started(source,Types.ENTITY);
            case BLOCK_ENTITIES -> {
                var outline=buffers.outlineBufferSource();
                //TODO 这么直接比较的吗大哥
                yield outline.getClass()==OutlineBufferSource.class && idle(outline.outlineBufferSource)
                        && (none || !started(source,Types.BLOCK));
            }
            case OVERLAYS -> idle(buffers.crumblingBufferSource()) && (none || !started(source,Types.OVERLAY));
            case TRANSLUCENT -> none;
            case TAIL -> true;
        };
    }

    private static boolean idle(MultiBufferSource.BufferSource source) {
        return source.getClass()==MultiBufferSource.BufferSource.class
                && source.lastSharedType==null && source.startedBuilders.isEmpty();
    }

    private static boolean started(MultiBufferSource.BufferSource source,RenderType[] types) {
        for (var type:types) if (source.startedBuilders.containsKey(type)) return true;
        return false;
    }

    private static void finish(MultiBufferSource.BufferSource source,RenderType[] types) {
        // A draw can append to a later type, so do not take a snapshot of the live set.
        for (var type:types) source.endBatch(type);
    }

    public void finish(Batch batch) {
        var shared=buffers.bufferSource();
        switch (batch) {
            case ENTITIES -> {
                shared.endLastBatch();
                finish(shared,Types.ENTITY);
            }
            case BLOCK_ENTITIES -> {
                finish(shared,Types.BLOCK);
                buffers.outlineBufferSource().endOutlineBatch();
            }
            case OVERLAYS -> {
                shared.endLastBatch();
                finish(shared,Types.OVERLAY);
                buffers.crumblingBufferSource().endBatch();
            }
            case TRANSLUCENT -> {
                shared.endBatch(RenderType.lines());
                shared.endBatch();
            }
            case TAIL -> shared.endLastBatch();
        }
    }
}

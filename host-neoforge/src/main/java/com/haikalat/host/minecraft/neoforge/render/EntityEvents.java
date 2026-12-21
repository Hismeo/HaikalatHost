package com.haikalat.host.minecraft.neoforge.render;

import com.haikalat.host.minecraft.access.EntityAccess;
import com.haikalat.host.minecraft.neoforge.stage.StageDelivery;
import com.haikalat.host.minecraft.model.WorldFont;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.ItemFrameRenderer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import net.neoforged.neoforge.client.event.RenderItemInFrameEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.common.NeoForge;

public final class EntityEvents {
    private final Minecraft game;
    private final WorldFont font;
    private boolean playerAccepted;

    public EntityEvents(Minecraft game, WorldFont font) { this.game=game; this.font=font; }

    @SuppressWarnings({"rawtypes","unchecked"})
    public boolean pre(LivingEntity e, LivingEntityRenderer renderer, State s, PoseStack pose, MultiBufferSource output) {
        playerAccepted=false;
        if (e instanceof AbstractClientPlayer p && renderer instanceof PlayerRenderer r) {
            if (NeoForge.EVENT_BUS.post(new RenderPlayerEvent.Pre(p,r,s.tick,pose,output,s.light)).isCanceled()) return false;
            playerAccepted=true;
        }
        return !NeoForge.EVENT_BUS.post(new RenderLivingEvent.Pre(e,renderer,s.tick,pose,output,s.light)).isCanceled();
    }

    @SuppressWarnings({"rawtypes","unchecked"})
    public void post(LivingEntity e, LivingEntityRenderer renderer, State s, PoseStack pose, MultiBufferSource output, boolean accepted) {
        if (accepted) NeoForge.EVENT_BUS.post(new RenderLivingEvent.Post(e,renderer,s.tick,pose,output,s.light));
        if (playerAccepted) NeoForge.EVENT_BUS.post(new RenderPlayerEvent.Post((AbstractClientPlayer)e,
                (PlayerRenderer)renderer,s.tick,pose,output,s.light));
    }

    @SuppressWarnings({"rawtypes","unchecked"})
    public boolean finishHidden(LivingEntity e, LivingEntityRenderer renderer, State s, PoseStack pose, MultiBufferSource output) {
        if (playerAccepted || ((EntityAccess)renderer).host$name(e)) return false;
        return StageDelivery.postEmptyLiving(new RenderNameTagEvent(e,e.getDisplayName(),renderer,pose,output,s.light,s.tick),
                new RenderLivingEvent.Post(e,renderer,s.tick,pose,output,s.light));
    }

    public boolean framed(ItemFrame frame,ItemFrameRenderer<?> renderer,PoseStack pose,
                          MultiBufferSource output,int light) {
        return !NeoForge.EVENT_BUS.post(new RenderItemInFrameEvent(frame,renderer,pose,output,light)).isCanceled();
    }

    public void name(Entity e, EntityRenderer<?> renderer, State s, PoseStack pose, MultiBufferSource output) {
        var event=NeoForge.EVENT_BUS.post(new RenderNameTagEvent(e,e.getDisplayName(),renderer,pose,output,s.light,s.tick));
        if (!event.canRender().isTrue() && !(event.canRender().isDefault() && ((EntityAccess)renderer).host$name(e))) return;
        double d=game.getEntityRenderDispatcher().distanceToSqr(e);
        if (!ClientHooks.isNameplateInRenderDistance(e,d)) return;
        var position=e.getAttachments().getNullable(EntityAttachment.NAME_TAG,0,e.getViewYRot(s.tick));
        if (position==null) return;
        s.nameX=(float)position.x; s.nameY=(float)position.y; s.nameZ=(float)position.z;
        s.background=game.options.getBackgroundOpacity(.25f);
        var content=e instanceof ItemFrame frame ? frame.getItem().getHoverName() : event.getContent();
        s.nameOffset="deadmau5".equals(content.getString())?-10:0;
        s.discrete=e.isDiscrete();
        font.name(content,s.name);
    }
}

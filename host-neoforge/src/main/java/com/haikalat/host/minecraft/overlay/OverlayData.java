package com.haikalat.host.minecraft.overlay;

import com.haikalat.host.minecraft.model.Assets;
import com.haikalat.host.minecraft.model.WorldFont;
import com.haikalat.host.minecraft.neoforge.render.Highlight;
import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.input.OverlayInput;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.levelgen.SingleThreadedRandomSource;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.shapes.CollisionContext;

public final class OverlayData implements OverlayInput {
    private static final Direction[] SIDES={Direction.DOWN,Direction.UP,Direction.NORTH,Direction.SOUTH,Direction.WEST,Direction.EAST,null};
    private final Minecraft game;
    private final ClientLevel level;
    private final LevelRenderer renderer;
    private final RenderBuffers buffers;
    private final WorldFont font;
    private final Cracks cracks;
    private final SingleThreadedRandomSource random=new SingleThreadedRandomSource(0);
    private final GlyphRun label=new GlyphRun();
    private Camera camera;
    private boolean selected;
    private DeltaTracker delta;
    private PoseStack pose;

    public OverlayData(Minecraft game, ClientLevel level, LevelRenderer renderer, RenderBuffers buffers, WorldFont font, Cracks cracks) {
        this.game=game;
        this.level=level;
        this.renderer=renderer;
        this.buffers=buffers;
        this.font=font;
        this.cracks=cracks;
    }

    public void prepare(Camera camera,boolean selected,DeltaTracker delta,PoseStack pose) {
        this.camera=camera;
        this.selected=selected;
        this.delta=delta;
        this.pose=pose;
    }

    public void release() {
        camera = null;
        delta = null;
        pose = null;
    }

    @Override public void damage(Sink sink) {
        if (cracks.progress().isEmpty()) return;
        for (var entry:cracks.progress().long2ObjectEntrySet()) {
            var pos=BlockPos.of(entry.getLongKey());
            if (camera.getPosition().distanceToSqr(pos.getX(),pos.getY(),pos.getZ())>1024) continue;
            var state=level.getBlockState(pos);
            if (state.getRenderShape()!=RenderShape.MODEL || entry.getValue().isEmpty()) continue;
            int texture=cracks.texture(entry.getValue().last().getProgress());
            if (texture==0) continue;
            var model=game.getBlockRenderer().getBlockModelShaper().getBlockModel(state);
            var data=model.getModelData(level,pos,state,level.getModelData(pos));
            var offset=state.getOffset(level,pos);
            long seed=state.getSeed(pos);
            for (var side:SIDES) {
                if (side!=null && !Block.shouldRenderFace(state,level,pos,side,pos.relative(side))) continue;
                random.setSeed(seed);
                var quads=model.getQuads(state,side,random,data,null);
                for (int i=0; i<quads.size(); i++) {
                    var q=quads.get(i);
                    sink.crack(pos.getX()+offset.x,pos.getY()+offset.y,pos.getZ()+offset.z,
                            texture,Assets.face(q.getDirection()),q.getVertices());
                }
            }
        }
    }

    @Override public boolean hasHighlight() {
        var hit=game.hitResult;
        return hit!=null && (hit.getType()==HitResult.Type.ENTITY || selected && hit.getType()==HitResult.Type.BLOCK);
    }

    @Override public void highlight(Sink sink) {
        var hit=game.hitResult;
        if (Highlight.cancelled(renderer,camera,hit,delta,pose,buffers.bufferSource()) || !(hit instanceof BlockHitResult block)) return;
        var p=block.getBlockPos();
        var state=level.getBlockState(p);
        if (state.isAir() || !level.getWorldBorder().isWithinBounds(p)) return;
        var shape=state.getShape(level,p,CollisionContext.of(camera.getEntity()));
        shape.forAllEdges((x,y,z,a,b,c) -> sink.line(x+p.getX(),y+p.getY(),z+p.getZ(),
                a+p.getX(),b+p.getY(),c+p.getZ(),0x66000000,2.5f));
    }

    @Override public void debug(Sink sink) {
        var markers=game.debugRenderer.gameTestDebugRenderer.markers;
        if (!markers.isEmpty()) {
            long now=Util.getMillis();
            var entries=markers.entrySet().iterator();
            while (entries.hasNext()) {
                var entry=entries.next();
                var marker=entry.getValue();
                if (marker.removeAtTime<now) { entries.remove(); continue; }
                var pos=entry.getKey();
                font.shape(Component.literal(marker.text).getVisualOrderText(),0xffffff,label);
                sink.marker(pos.getX(),pos.getY(),pos.getZ(),Assets.rgba(marker.color),label);
            }
        }
        if (!game.getEntityRenderDispatcher().shouldRenderHitBoxes() || game.showOnlyReducedInfo()) return;
        for (var e:level.entitiesForRendering()) {
            if (e.isInvisible() || e==camera.getEntity() && !camera.isDetached()) continue;
            var box=e.getBoundingBox();
            net.minecraft.world.phys.shapes.Shapes.create(box).forAllEdges((x,y,z,a,b,c)->sink.line(x,y,z,a,b,c,-1,2));
            var eye=e.getEyePosition();
            var tip=eye.add(e.getLookAngle().scale(2));
            sink.line(eye.x,eye.y,eye.z,tip.x,tip.y,tip.z,0xffff0000,2);
        }
    }

    @Override public boolean chunkBorders() { return game.debugRenderer.renderChunkborder && !game.showOnlyReducedInfo(); }
    @Override public boolean sectionPaths() { return game.sectionPath; }
    @Override public boolean sectionVisibility() { return game.sectionVisibility; }
}

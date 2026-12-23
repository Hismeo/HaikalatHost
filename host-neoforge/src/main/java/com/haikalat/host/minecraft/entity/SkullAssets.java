package com.haikalat.host.minecraft.entity;

import com.haikalat.host.minecraft.model.TextureKeys;
import com.haikalat.host.minecraft.model.Assets;
import com.haikalat.host.minecraft.model.Models;
import com.haikalat.host.renderer.api.input.BlockEntityBatch.SkullShape;
import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.blockentity.SkullBlockRenderer;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.SkullBlock.Types;
import net.minecraft.world.level.block.WallSkullBlock;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import java.util.EnumMap;

/** Only built-in layers are converted. An extension registered by CreateSkullModels
 * keeps its own renderer and never causes a second registration event. */
//TODO 没必要拿出啊
final class SkullAssets {
    private final Minecraft game;
    private final TextureKeys textures;
    private final Models models;
    private final EnumMap<Types,SkullShape> shapes = new EnumMap<>(Types.class);

    SkullAssets(Minecraft game, TextureKeys textures,Models models) {
        this.game = game;
        this.textures = textures;
        this.models=models;
    }

    static boolean accepts(State s,BlockState state) {
        if (!(state.getBlock() instanceof AbstractSkullBlock block) || !(block.getType() instanceof Types type))
            return false;
        if (state.getBlock() instanceof WallSkullBlock) {
            var side=state.getValue(WallSkullBlock.FACING);
            s.facing=Assets.face(side);
            s.angle=RotationSegment.convertToDegrees(RotationSegment.convertToSegment(side.getOpposite()));
        } else if (state.hasProperty(SkullBlock.ROTATION)) {
            s.facing=null;
            s.angle=RotationSegment.convertToDegrees(state.getValue(SkullBlock.ROTATION));
        } else return false;
        s.skull.dragon=type==Types.DRAGON;
        return SkullBlockRenderer.SKIN_BY_TYPE.containsKey(type);
    }

    void read(State s,SkullBlockEntity block,float tick) {
        var type=(Types)((AbstractSkullBlock)block.getBlockState().getBlock()).getType();
        var skull=s.skull;
        var shape=shapes.get(type);
        if (shape==null) shapes.put(type,shape=bake(type));
        skull.shape=shape;
        skull.animation=block.getAnimation(tick);
        var profile=block.getOwnerProfile();
        skull.translucent=type==Types.PLAYER && profile!=null;
        var texture=skull.translucent ? game.getSkinManager().getInsecureSkin(profile.gameProfile()).texture()
                : SkullBlockRenderer.SKIN_BY_TYPE.get(type);
        skull.texture=textures.key(texture);
    }

    private SkullShape bake(Types type) {
        var layer=switch (type) {
            case SKELETON -> ModelLayers.SKELETON_SKULL;
            case WITHER_SKELETON -> ModelLayers.WITHER_SKELETON_SKULL;
            case ZOMBIE -> ModelLayers.ZOMBIE_HEAD;
            case PLAYER -> ModelLayers.PLAYER_HEAD;
            case CREEPER -> ModelLayers.CREEPER_HEAD;
            case DRAGON -> ModelLayers.DRAGON_SKULL;
            case PIGLIN -> ModelLayers.PIGLIN_HEAD;
        };
        var root=game.getEntityModels().bakeLayer(layer);
        var part=root.getChild("head");
        var head=models.part(part);
        return switch (type) {
            case DRAGON -> new SkullShape(head,head,models.part(part.getChild("jaw")),null,null);
            case PIGLIN -> new SkullShape(head,head,null,models.part(part.getChild("left_ear")),
                    models.part(part.getChild("right_ear")));
            default -> new SkullShape(models.part(root),head,null,null,null);
        };
    }
}

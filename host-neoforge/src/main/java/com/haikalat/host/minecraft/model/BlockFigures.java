package com.haikalat.host.minecraft.model;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.ItemMesh;
import java.util.IdentityHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.SingleThreadedRandomSource;
import net.neoforged.neoforge.client.model.data.ModelData;

/** Shared static block geometry used by entities. Retain a mesh only when one
 * material, one light and one uniform tint describe every authored vertex. */
public final class BlockFigures {
    private static final Direction[] SIDES={Direction.DOWN,Direction.UP,Direction.NORTH,Direction.SOUTH,
            Direction.WEST,Direction.EAST,null};
    private static final ModelResourceLocation FRAME=ModelResourceLocation.vanilla("item_frame","map=false");
    private static final ModelResourceLocation GLOW=ModelResourceLocation.vanilla("glow_item_frame","map=false");

    private final Minecraft game;
    private final SingleThreadedRandomSource random=new SingleThreadedRandomSource(42);
    private final IdentityHashMap<BakedModel,Geometry> resolved=new IdentityHashMap<>();

    public BlockFigures(Minecraft game) { this.game=game; }

    public Geometry frame(boolean glow) {
        var model=game.getModelManager().getModel(glow ? GLOW : FRAME);
        return read(model,null,null);
    }

    public Geometry block(BlockState state) {
        if (state.getRenderShape()==RenderShape.INVISIBLE) return Geometry.EMPTY;
        if (state.getRenderShape()!=RenderShape.MODEL) return null;
        var model=game.getBlockRenderer().getBlockModel(state);
        if (model.getClass()!=SimpleBakedModel.class) return null;
        random.setSeed(42);
        var layers=model.getRenderTypes(state,random,ModelData.EMPTY).asList();
        if (layers.size()!=1) return null;
        var layer=layers.getFirst();
        if (layer!=RenderType.solid() && layer!=RenderType.cutout() && layer!=RenderType.cutoutMipped()) return null;
        return read(model,state,layer);
    }

    private Geometry read(BakedModel model,BlockState state,RenderType layer) {
        if (model.getClass()!=SimpleBakedModel.class) return null;
        var known=resolved.get(model);
        if (known!=null) return known==Geometry.EMPTY ? null : known;
        var mesh=new ItemMesh();
        for (var side:SIDES) {
            random.setSeed(42);
            var faces=model.getQuads(state,side,random,ModelData.EMPTY,layer);
            for (var face:faces) {
                int[] words=face.getVertices();
                if (face.isTinted() || words.length!=32 || (words[6]|words[14]|words[22]|words[30])!=0) {
                    resolved.put(model,Geometry.EMPTY);
                    return null;
                }
                var axis=face.getDirection();
                mesh.quad(words,-1,axis.getStepX(),axis.getStepY(),axis.getStepZ(),true);
            }
        }
        mesh.freeze();
        var shape=mesh.shape();
        resolved.put(model,shape);
        return shape==Geometry.EMPTY ? null : shape;
    }
}

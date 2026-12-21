package com.haikalat.host.minecraft.section;

import com.haikalat.host.minecraft.blaze3d.Layers;
import com.haikalat.host.minecraft.model.Assets;
import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.FaceCorners;
import com.haikalat.host.renderer.api.input.SectionInput.ModelSink;
import net.minecraft.client.color.block.BlockColors;
import java.util.List;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.MultiPartBakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.common.util.TriState;

/** Only the exact 1.21.1 simple model has fixed lists and ignores position, seed and model
 * data. Keep borrowed arrays for one resource generation. Culling, tint, AO and offsets
 * still depend on the block and the current captured neighborhood. */
final class FixedBlockModel {
    private record Quad(int[] words, int color, Direction direction, Cell.Face normal, boolean shade, boolean ao, int corners) {}
    private record Faces(Direction side, Cell.Face cullFace, Quad[] quads) {}

    private final Faces[] faces=new Faces[7];
    private final Layer[] layers;
    private final TriState[] ambient;
    private int available;

    int available() { return available; }

    boolean local() {
        if (layers.length!=1 || layers[0]==Layer.TRIPWIRE) return false;
        for (var group:faces) if (group!=null)
            for (var q:group.quads) if (q.color>=0) return false;
        return true;
    }

    static boolean staticParts(MultiPartBakedModel model) {
        // This includes the default child that delegates the AO decision, even when
        // its selector does not match. Never try a dynamic child to see if it is stable.
        if (model.getClass()!=MultiPartBakedModel.class || model.selectors.size()>64) return false;
        for (var selector:model.selectors)
            if (selector.getRight().getClass()!=SimpleBakedModel.class) return false;
        return true;
    }

    static FixedBlockModel multipart(BlockState state,MultiPartBakedModel model,RandomSource rng,Direction[] sides) {
        if (!staticParts(model)) return null;
        var types=model.getRenderTypes(state,rng,ModelData.EMPTY).asList();
        // Different layers may select different children. Only retain a single proven list.
        if (types.size()!=1) return null;
        return new FixedBlockModel(state,model,model,rng,sides,types);
    }

    FixedBlockModel(BlockState state,SimpleBakedModel model,BakedModel ambientSource,RandomSource rng,Direction[] sides) {
        this(state,model,ambientSource,rng,sides,model.getRenderTypes(state,rng,ModelData.EMPTY).asList());
    }

    private FixedBlockModel(BlockState state,BakedModel model,BakedModel ambientSource,RandomSource rng,
                            Direction[] sides,List<RenderType> types) {
        layers=new Layer[types.size()];
        ambient=new TriState[types.size()];
        for (int k=0;k<types.size();k++) {
            layers[k]=Layers.of(types.get(k));
            ambient[k]=ambientSource.useAmbientOcclusion(state,ModelData.EMPTY,types.get(k));
        }
        for (int k=0;k<faces.length;k++) {
            Direction side=k==6 ? null : sides[k];
            var source=model instanceof SimpleBakedModel ? model.getQuads(state,side,rng)
                    : model.getQuads(state,side,rng,ModelData.EMPTY,types.getFirst());
            if (source.isEmpty()) continue;
            Quad[] data=new Quad[source.size()];
            for (int j=0;j<data.length;j++) {
                var q=source.get(j);
                var normal=q.getDirection();
                var axis=Assets.face(normal);
                var words=q.getVertices();
                data[j]=new Quad(words,q.isTinted() ? q.getTintIndex() : -1,normal,
                        axis,q.isShade(),q.hasAmbientOcclusion(),FaceCorners.order(axis,words));
            }
            faces[k]=new Faces(side,side==null ? null : Assets.face(side),data);
            available |= 1<<k;
        }
    }

    void emit(BlockState state, Region region, BlockColors colors, BlockPos.MutableBlockPos pos,
              int cell, FaceVisibility occlusion, boolean smooth, int candidates, ModelSink sink) {
        int mask=available & (candidates | 64);
        if (mask==0) return;
        var offset=state.hasOffsetFunction() ? state.getOffset(region,pos) : Vec3.ZERO;
        for (int i=0;i<layers.length;i++) {
            boolean ao=smooth && switch (ambient[i]) {
                case DEFAULT -> state.getLightEmission(region,pos)==0;
                case TRUE -> true;
                case FALSE -> false;
            };
            for (int bits=mask;bits!=0;bits&=bits-1) {
                Faces group=faces[Integer.numberOfTrailingZeros(bits)];
                var side=group.side;
                if (side!=null && !occlusion.visible(region,state,pos,side,cell+group.cullFace.step)) continue;
                for (Quad q:group.quads) {
                    int tint=q.color<0 ? -1 : Assets.rgba(colors.getColor(state,region,pos,q.color)|0xff000000);
                    float shade=region.getShade(q.direction,q.shade);
                    if (q.corners!=FaceCorners.GENERAL && offset==Vec3.ZERO) {
                        sink.cube(layers[i],q.normal,q.words,tint,shade,ao && q.ao,group.cullFace,q.corners);
                    } else {
                        sink.quad(layers[i],q.normal,q.words,tint,shade,
                                ao && q.ao,(float)offset.x,(float)offset.y,(float)offset.z,group.cullFace);
                    }
                }
            }
        }
    }
}

package com.haikalat.host.renderer.entity.render;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.input.EntityBatch;
import com.haikalat.host.renderer.api.input.EntityBatch.Framed;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.external.ExternalGateway;
import com.haikalat.host.renderer.item.Items;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

/** Fixed block models on entities share one material and the same geometry
 * arena as other rigid parts. Only the mounted item's own renderer may take over. */
public final class BlockDisplays {
    private static final float RAD=(float)Math.PI/180;
    private final Matrix4f pose=new Matrix4f(),board=new Matrix4f();
    private final Quaternionf turn=new Quaternionf();
    private final ModelDraw draw;
    private final Items items;
    private final ExternalGateway gateway;

    public BlockDisplays(ModelDraw draw,Items items,ExternalGateway gateway) {
        this.draw=draw;
        this.items=items;
        this.gateway=gateway;
    }

    public void tnt(State state,Matrix4fc base,int atlas) {
        pose.set(base).translate(0,.5f,0);
        float size=expansion(state.display.fuse,state.tick);
        if (size!=1) pose.scale(size);
        pose.rotate(turn.rotationY(-90*RAD)).translate(-.5f,-.5f,.5f).rotate(turn.rotationY(90*RAD));
        // The two game rotations do not cancel exactly at float precision.
        // Keep the unscaled basis so normal bytes round like the source pose.
        board.set(base).rotate(turn.rotationY(-90*RAD)).rotate(turn.rotationY(90*RAD));
        emit(state,state.display.block,pose,board,atlas,flash(state.display.fuse));
    }

    public void flower(State state,Geometry block,Matrix4fc arm,int atlas) {
        pose.set(arm).translate(-1.1875f,1.0625f,-.9375f).translate(.5f,.5f,.5f)
                .scale(.5f).rotate(turn.rotationX(-90*RAD)).translate(-.5f,-.5f,-.5f);
        board.set(arm).rotate(turn);
        emit(state,block,pose,board,atlas,0);
    }

    public void carried(State state,Geometry block,Matrix4fc parent,int atlas) {
        pose.set(parent).translate(0,.6875f,-.75f)
                .rotate(turn.rotationX(20*RAD)).rotate(turn.rotationY(45*RAD))
                .translate(.25f,.1875f,.25f).scale(-.5f,-.5f,.5f).rotate(turn.rotationY(90*RAD));
        emit(state,block,pose,pose,atlas,0);
    }

    public void cargo(State state,Matrix4fc cart,int atlas) {
        var cargo=state.display;
        if (cargo.block==Geometry.EMPTY) return;
        // The cart mesh has already flipped its local X/Y basis. Contents use the prior basis.
        pose.set(cart).scale(-1,-1,1).scale(.75f).translate(-.5f,(cargo.offset-8)/16f,.5f)
                .rotate(turn.rotationY(90*RAD));
        float size=expansion(cargo.fuse,state.tick);
        if (size!=1) pose.scale(size);
        emit(state,pose,atlas,flash(cargo.fuse));
    }

    static float expansion(int fuse,float tick) {
        if (fuse<0 || fuse-tick+1>=10) return 1;
        float phase=Math.clamp(1-(fuse-tick+1)/10,0f,1f);
        phase*=phase;
        return 1+.3f*(phase*phase);
    }

    static int flash(int fuse) { return fuse>=0 && (fuse/5&1)==0 ? 192 : 0; }

    public void frame(EntityBatch input,State state,Matrix4fc base,int atlas,Slot target) {
        var d=state.display;
        pose.set(base).translate(-state.offsetX,-state.offsetY,-state.offsetZ)
                .translate(d.stepX*.46875f,d.stepY*.46875f,d.stepZ*.46875f)
                .rotate(turn.rotationX(d.pitch*RAD)).rotate(turn.rotationY((180-d.yaw)*RAD));
        if (d.block!=null) emit(state,board.set(pose).translate(-.5f,-.5f,-.5f),atlas,0);
        if (!d.occupied) return;
        pose.translate(0,0,state.hidden?.5f:.4375f).rotate(turn.rotationZ(d.turn*45*RAD));
        Framed content=input.frameItem(state,pose);
        gateway.returned();
        if (content==Framed.SKIP) return;
        int light=d.glow ? 0xf000f0 : state.light;
        if (content==Framed.ITEM) items.mounted(state.item,pose,.5f,target,light,state.outline,0);
        else {
            pose.scale(.5f);
            gateway.beforeObject();
            try { input.frameExtension(state,pose,light); }
            finally { gateway.returned(); }
        }
    }

    private void emit(State state,Matrix4fc transform,int atlas,int overlay) {
        emit(state,state.display.block,transform,transform,atlas,overlay);
    }

    private void emit(State state,Geometry block,Matrix4fc transform,Matrix4fc normals,int atlas,int overlay) {
        draw.material(Slot.MAIN,Style.SOLID,atlas,state.light,-1,overlay);
        draw.geometry(block,transform,normals);
        if (state.outline!=0) {
            draw.material(Slot.OUTLINE,Style.OUTLINE,atlas,0,state.outline);
            draw.geometry(block,transform);
        }
    }
}

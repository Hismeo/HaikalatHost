package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.api.input.BlockEntityBatch.Side;
import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.model.WorldText;
import com.haikalat.host.renderer.resource.material.Style;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

public final class Signs {
    private final Matrix4f anchor=new Matrix4f(),pose=new Matrix4f();

    public void render(ModelDraw draw, WorldText text, State s, Matrix4fc base) {
        float scale=s.hanging?1:2f/3;
        anchor.set(base).translate(.5f,s.hanging?.625f:.5f,.5f).rotateY(-(float)Math.toRadians(s.angle));
        if (!s.hanging && !s.standing) anchor.translate(0,-.3125f,-.4375f);
        pose.set(anchor).scale(scale,-scale,-scale);
        draw.atlas(s.material,s.light);
        draw.draw(s.body,pose);
        if (s.damageTexture!=0) {
            draw.material(Slot.MAIN,Style.DAMAGE,s.damageTexture,s.light,-1);
            draw.draw(s.body,pose);
        }
        face(draw,text,s,s.front,false);
        face(draw,text,s,s.back,true);
    }

    private void face(ModelDraw draw, WorldText text, State s, Side side, boolean back) {
        float scale=(s.hanging?.9f:2f/3)/64;
        pose.set(anchor);
        if (back) pose.rotateY((float)Math.PI);
        pose.translate(0,s.hanging?-.32f:1f/3,s.hanging?.073f:.046666667f).scale(scale,-scale,scale);
        for (int i=0; i<4; i++) {
            var line=side.lines[i];
            text.sign(pose,line,-(int)line.width/2,(i-2)*s.lineHeight,side.glowing?0xf000f0:s.light,draw.fog());
        }
    }
}

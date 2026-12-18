package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

public final class Skulls {
    private final Matrix4f pose=new Matrix4f();

    public void render(ModelDraw draw, State s, Matrix4fc base) {
        var skull=s.skull;
        var rig=skull.shape;
        if (s.facing==null) pose.set(base).translate(.5f,0,.5f);
        else pose.set(base).translate(.5f-.25f*s.facing.x,.25f,.5f-.25f*s.facing.z);
        pose.scale(-1,-1,1);
        rig.head().ry=s.angle*(float)(Math.PI/180);
        rig.head().rx=0;
        float phase=skull.animation*(float)Math.PI*.2f;
        if (rig.jaw()!=null) {
            pose.translate(0,-.374375f,0).scale(.75f);
            rig.jaw().rx=(float)(1+Math.sin(phase))*.2f;
        } else if (rig.leftEar()!=null) {
            rig.leftEar().rz=-(float)(Math.cos(phase*1.2f)+2.5)*.2f;
            rig.rightEar().rz=(float)(Math.cos(phase)+2.5)*.2f;
        }
        draw.shared(skull.translucent ? Style.TRANSPARENT : Style.OFFSET_MODEL,skull.texture,s.light);
        draw.draw(rig.root(),pose);
        if (s.damageTexture!=0) {
            draw.material(Slot.MAIN,Style.DAMAGE,s.damageTexture,s.light,-1);
            draw.draw(rig.root(),pose);
        }
    }
}

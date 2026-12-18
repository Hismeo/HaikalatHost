package com.haikalat.host.renderer.entity.render;

import com.haikalat.host.renderer.scene.GameAngles;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.Color;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

public final class Projectiles {
    private final Matrix4f pose=new Matrix4f();
    private final ModelDraw draw;
    public Projectiles(ModelDraw draw) { this.draw=draw; }

    public void orb(State s, Matrix4fc base, FrameInput frame) {
        pose.set(base).translate(0,.1f,0).rotate(frame.rotation()).scale(.3f);
        float u=(s.icon%4)*.25f,v=(s.icon/4)*.25f,time=s.bob*.5f;
        int color=Color.rgba((GameAngles.sin(time)+1)*.5f,1,(GameAngles.sin(time+4.1887902f)+1)*.1f,.5f);
        draw.material(Slot.MAIN,Style.TRANSPARENT,s.texture,s.light,color);
        draw.vertex(pose,-.5f,-.25f,0,color,u,v+.25f);
        draw.vertex(pose,.5f,-.25f,0,color,u+.25f,v+.25f);
        draw.vertex(pose,.5f,.75f,0,color,u+.25f,v);
        draw.vertex(pose,-.5f,.75f,0,color,u,v);
    }

    public void arrow(State s, Matrix4fc base) {
        float shake=s.shake-s.tick;
        pose.set(base).rotateY((float)Math.toRadians(s.yaw-90)).rotateZ((float)Math.toRadians(s.pitch));
        if (shake>0) pose.rotateZ((float)Math.toRadians(-GameAngles.sin(shake*3)*shake));
        pose.rotateX((float)Math.PI/4).scale(.05625f).translate(-4,0,0);
        draw.material(Slot.MAIN,Style.MODEL,s.texture,s.light,-1);
        mesh(-1);
        if (s.outline!=0) {
            draw.material(Slot.OUTLINE,Style.OUTLINE,s.texture,s.light,s.outline);
            mesh(s.outline);
        }
    }

    private void mesh(int tint) {
        draw.vertex(pose,-7,-2,-2,tint,0,.15625f);
        draw.vertex(pose,-7,-2,2,tint,.15625f,.15625f);
        draw.vertex(pose,-7,2,2,tint,.15625f,.3125f);
        draw.vertex(pose,-7,2,-2,tint,0,.3125f);
        for (int i=0; i<4; i++) {
            pose.rotateX((float)Math.PI/2);
            draw.vertex(pose,-8,-2,0,tint,0,0);
            draw.vertex(pose,8,-2,0,tint,.5f,0);
            draw.vertex(pose,8,2,0,tint,.5f,.15625f);
            draw.vertex(pose,-8,2,0,tint,0,.15625f);
        }
    }
}

package com.haikalat.host.renderer.entity.layer;

import com.haikalat.host.renderer.api.input.EntityBatch;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.model.WorldText;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.Color;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

public final class Effects {
    private final ModelDraw draw;
    private final WorldText text;
    private final EntityBatch.Surface surface=new EntityBatch.Surface();
    private final Matrix4f pose=new Matrix4f();

    public Effects(ModelDraw draw, WorldText text) { this.draw=draw; this.text=text; }

    public void name(State s, FrameInput frame, Matrix4fc base) {
        if (s.name.size()==0) return;
        pose.set(base).translate(s.nameX,s.nameY+.5f,s.nameZ).rotate(frame.rotation()).scale(.025f,-.025f,.025f);
        float x=-(int)s.name.width/2, y=s.nameOffset;
        int background=s.background>0?Color.alpha(0,s.background):0;
        text.name(pose,s.name,x,y,s.light,background,draw.fog(),!s.discrete);
    }

    public void fire(State s, FrameInput frame, Matrix4fc base) {
        float scale=s.width*1.4f;
        if (scale<=.00001f || !Float.isFinite(s.height)) return;
        float height=s.height/scale;
        var q=frame.rotation();
        float angle=2*(float)Math.atan2(q.y(),q.w());
        pose.set(base).scale(scale).rotateY(angle).translate(0,0,.3f-.02f*(int)height);
        float width=.5f;
        draw.material(Slot.MAIN,Style.MODEL,s.fire0.texture(),240,-1);
        for (int i=0; height>0 && i<512; i++,height-=.45f) {
            var icon=(i&1)==0?s.fire0:s.fire1;
            float left=(i&2)==0?icon.u0():icon.u1(), right=(i&2)==0?icon.u1():icon.u0();
            float y=.45f*i,z=-.03f*i;
            draw.vertex(pose,-width,y,z,-1,left,icon.v1());
            draw.vertex(pose,width,y,z,-1,right,icon.v1());
            draw.vertex(pose,width,y+1.4f,z,-1,right,icon.v0());
            draw.vertex(pose,-width,y+1.4f,z,-1,left,icon.v0());
            width*=.9f;
        }
    }

    public void shadow(EntityBatch input, State s, FrameInput frame, float strength) {
        double dx=s.x-frame.x(), dy=s.y-frame.y(), dz=s.z-frame.z();
        if (strength<=0) return;
        float r=Math.min(s.shadowRadius,32);
        var q=surface;
        pose.translation((float)dx,(float)dy,(float)dz);
        draw.material(Slot.MAIN,Style.DECAL,s.shadowTexture,0xf000f0,-1);
        int y0=(int)Math.floor(s.y-Math.min(strength*2,r));
        for (int z=(int)Math.floor(s.z-r); z<=s.z+r; z++) {
            for (int x=(int)Math.floor(s.x-r); x<=s.x+r; x++) {
                for (int y=y0; y<=s.y; y++) {
                    if (!input.shadow(x,y,z,q)) continue;
                    float alpha=(strength-(float)(s.y-y)*.5f)*.5f*q.brightness;
                    if (alpha<=0) continue;
                    int c=Color.alpha(-1,alpha);
                    float a=(float)(x+(double)q.x0-s.x), b=(float)(x+(double)q.x1-s.x);
                    float top=(float)(z+(double)q.z0-s.z), bottom=(float)(z+(double)q.z1-s.z);
                    float h=(float)(y+(double)q.y-s.y);
                    shadowPoint(a,h,top,r,c);
                    shadowPoint(a,h,bottom,r,c);
                    shadowPoint(b,h,bottom,r,c);
                    shadowPoint(b,h,top,r,c);
                }
            }
        }
    }

    private void shadowPoint(float x,float y,float z,float r,int c) {
        draw.vertex(pose,x,y,z,c,.5f-x/(2*r),.5f-z/(2*r));
    }
}

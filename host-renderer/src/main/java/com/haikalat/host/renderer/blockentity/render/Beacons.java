package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.Color;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

public final class Beacons {
    private final Matrix4f inner=new Matrix4f(), outer=new Matrix4f();
    private final Quaternionf spin=new Quaternionf();
    private static final float[] INNER={0,.2f,.2f,0,0,-.2f,-.2f,0};
    private static final float[] OUTER={-.25f,-.25f,.25f,-.25f,.25f,.25f,-.25f,.25f};

    public void render(ModelDraw draw, State s,Matrix4fc base) {
        float time=s.beamTime;
        float phase=-time*.2f-(float)Math.floor(-time*.1f);
        float bottomV=phase-(float)Math.floor(phase)-1;
        outer.set(base).translate(.5f,0,.5f);
        inner.set(outer).rotate(spin.rotationY((time*2.25f-45)*(float)(Math.PI/180)));
        int y=0;
        for (int i=0; i<s.beams; i++) {
            int height=i==s.beams-1?1024:s.height[i], top=y+height;
            draw.endShared();
            draw.material(Slot.MAIN,Style.BEAM,s.beamTexture,0xf000f0,-1);
            prism(draw,inner,INNER,Color.alpha(s.color[i],1),y,top,bottomV,bottomV+height*2.5f);
            draw.material(Slot.MAIN,Style.GLOW,s.beamTexture,0xf000f0,-1);
            prism(draw,outer,OUTER,Color.alpha(s.color[i],32f/255),y,top,bottomV,bottomV+height);
            y=top;
        }
    }

    private static void prism(ModelDraw draw,Matrix4fc pose,float[] shape,int color,
                              int y,int top,float bottomV,float topV) {
        for (int j=0; j<8; j+=2) {
            int k=(j+2)&7;
            draw.vertex(pose,shape[j],top,shape[j+1],color,1,topV);
            draw.vertex(pose,shape[j],y,shape[j+1],color,1,bottomV);
            draw.vertex(pose,shape[k],y,shape[k+1],color,0,bottomV);
            draw.vertex(pose,shape[k],top,shape[k+1],color,0,topV);
        }
    }
}

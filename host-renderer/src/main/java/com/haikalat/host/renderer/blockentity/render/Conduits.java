package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.api.asset.Part;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.GameAngles;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Each part has a separate pivot. The eye faces the viewer independently of the cage. */
public final class Conduits {
    private static final float PI=(float)Math.PI, RAD=(float)(Math.PI/180);
    private final Matrix4f pose=new Matrix4f();
    private final Quaternionf turn=new Quaternionf();
    private final Vector3f axis=new Vector3f(.5f,1,.5f).normalize();

    public void render(ModelDraw draw, State s, Matrix4fc base, float tick) {
        var c=s.conduit;
        if (!c.active) {
            pose.set(base).translate(.5f,.5f,.5f).rotate(turn.rotationY(c.rotation*RAD));
            part(draw,s,c.casing,c.shell,Style.SOLID);
            return;
        }
        float bob=GameAngles.sin((c.time+tick)*.1f)*.5f+.5f;
        float center=.3f+(bob*bob+bob)*.2f;
        pose.set(base).translate(.5f,center,.5f).rotate(turn.rotationAxis(c.rotation*(180/PI)*RAD,axis));
        part(draw,s,c.activeCasing,c.cage,Style.MODEL);
        int phase=c.time/66%3;
        Sprite wind=phase==1 ? c.vertical : c.horizontal;
        pose.set(base).translate(.5f,.5f,.5f);
        if (phase==1) pose.rotate(turn.rotationX(PI/2));
        else if (phase==2) pose.rotate(turn.rotationZ(PI/2));
        part(draw,s,wind,c.wind,Style.MODEL);
        pose.set(base).translate(.5f,.5f,.5f).scale(.875f).rotate(turn.rotationXYZ(PI,0,PI));
        part(draw,s,wind,c.wind,Style.MODEL);
        pose.set(base).translate(.5f,center,.5f).scale(.5f)
                .rotate(turn.rotationYXZ(-c.yaw*RAD,c.pitch*RAD,PI)).scale(4f/3);
        part(draw,s,c.hunting ? c.open : c.closed,c.eye,Style.MODEL);
    }

    private void part(ModelDraw draw, State s, Sprite sprite, Part part, Style style) {
        if (style==Style.SOLID) draw.atlas(sprite,s.light,style,-1);
        else draw.sharedAtlas(sprite,s.light,style);
        draw.draw(part,pose);
        if (s.damageTexture!=0) {
            draw.material(Slot.MAIN,Style.DAMAGE,s.damageTexture,s.light,-1);
            draw.draw(part,pose);
        }
    }
}

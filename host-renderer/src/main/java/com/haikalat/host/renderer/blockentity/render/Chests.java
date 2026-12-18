package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

public final class Chests {
    private final Quaternionf turn=new Quaternionf();
    private final Matrix4f pose=new Matrix4f();
    private final Matrix4f animated=new Matrix4f();

    public void render(ModelDraw draw, State s, Matrix4fc base) {
        pose.set(base).translate(.5f,.5f,.5f).rotate(turn.rotationY(-s.angle*((float)Math.PI/180))).translate(-.5f,-.5f,-.5f);
        float rest=1-s.open;
        float pitch=-(1-rest*rest*rest)*(float)Math.PI/2;
        draw.atlas(s.material,s.light);
        geometry(draw,s,pitch);
        if (s.damageTexture!=0) {
            draw.material(Slot.MAIN,Style.DAMAGE,s.damageTexture,s.light,-1);
            geometry(draw,s,pitch);
        }
    }

    private void geometry(ModelDraw draw,State s,float pitch) {
        draw.geometry(s.lid.mesh,animated.set(pose).translate(s.lid.x,s.lid.y,s.lid.z).rotate(turn.rotationX(pitch)));
        draw.geometry(s.lock.mesh,animated.set(pose).translate(s.lock.x,s.lock.y,s.lock.z).rotate(turn.rotationX(pitch)));
        draw.draw(s.body,pose);
    }
}

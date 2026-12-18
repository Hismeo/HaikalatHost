package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.api.input.BlockEntityBatch.Pot;
import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.GameAngles;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

/** The base and decorated sides move together about the center of the bottom face. */
public final class DecoratedPots {
    private final Matrix4f pose = new Matrix4f();
    private final Quaternionf turn = new Quaternionf();

    public void render(ModelDraw draw, State s, Matrix4fc base, float tick) {
        Pot pot = s.pot;
        pose.set(base).translate(.5f,0,.5f).rotate(turn.rotationY((180-s.angle)*((float)Math.PI/180)))
                .translate(-.5f,0,-.5f);
        if (pot.duration > 0) wobble((pot.elapsed+tick)/pot.duration,pot.positive);
        draw.sharedAtlas(s.material,s.light,Style.SOLID);
        for (int i=0; i<3; i++) draw.draw(pot.parts[i],pose);
        for (int i=0; i<pot.sides.length; i++) {
            draw.sharedAtlas(pot.sides[i],s.light,Style.SOLID);
            draw.draw(pot.parts[3+i],pose);
        }
        if (s.damageTexture!=0) {
            draw.material(Slot.MAIN,Style.DAMAGE,s.damageTexture,s.light,-1);
            for (var part : pot.parts) draw.draw(part,pose);
        }
    }

    private void wobble(float phase,boolean accepted) {
        if (phase < 0 || phase > 1) return;
        if (accepted) {
            float angle = phase * (float)(2*Math.PI);
            float pitch = -1.5f * (GameAngles.cos(angle)+.5f) * GameAngles.sin(angle*.5f);
            pose.rotateAround(turn.rotationX(pitch / 64),.5f,0,.5f);
            pose.rotateAround(turn.rotationZ(GameAngles.sin(angle) / 64),.5f,0,.5f);
        } else {
            float yaw = GameAngles.sin(-phase*3*(float)Math.PI) * .125f * (1-phase);
            pose.rotateAround(turn.rotationY(yaw),.5f,0,.5f);
        }
    }
}

package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.GameAngles;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

/** The backing uses the shared material. Patterns use their own fixed sheet. */
public final class Banners {
    private final Matrix4f pose = new Matrix4f();
    private final Quaternionf turn = new Quaternionf();

    public void render(ModelDraw draw, State s, Matrix4fc base, float tick) {
        var b=s.banner;
        pose.set(base).translate(.5f,s.standing ? .5f : -1f/6,.5f)
                .rotate(turn.rotationY(-s.angle*((float)Math.PI/180)));
        if (!s.standing) pose.translate(0,-.3125f,-.4375f);
        pose.scale(2f/3,-2f/3,-2f/3);
        float phase = (Math.floorMod(b.time + 7*s.x + 9*s.y + 13*s.z,100) + tick) / 100;
        b.cloth.y = -2;
        b.cloth.rx = (-.0125f + .01f*GameAngles.cos((float)(2*Math.PI)*phase)) * (float)Math.PI;
        draw.sharedAtlas(s.material,s.light,Style.SOLID);
        backing(draw,s);
        if (s.damageTexture!=0) {
            draw.material(Slot.MAIN,Style.DAMAGE,s.damageTexture,s.light,-1);
            backing(draw,s);
        }
        for (int i=0; i<b.count; i++) {
            draw.atlas(b.patterns[i],s.light,Style.BANNER_PATTERN,b.tints[i]);
            draw.draw(b.cloth,pose);
        }
    }

    private void backing(ModelDraw draw, State s) {
        if (s.standing) draw.draw(s.banner.pole,pose);
        draw.draw(s.banner.bar,pose);
        draw.draw(s.banner.cloth,pose);
    }
}

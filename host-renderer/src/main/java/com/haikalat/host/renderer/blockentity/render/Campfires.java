package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.api.asset.ItemMesh;
import com.haikalat.host.renderer.api.input.BlockEntityBatch;
import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.external.ExternalGateway;
import com.haikalat.host.renderer.item.Items;
import com.haikalat.host.renderer.model.ModelDraw;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

public final class Campfires {
    private final ItemMesh mesh = new ItemMesh();
    private final Matrix4f pose = new Matrix4f();
    private final Quaternionf turn = new Quaternionf();
    private final Items items;
    private final ModelDraw draw;
    private final ExternalGateway gateway;

    public Campfires(ModelDraw draw, ExternalGateway gateway) {
        this.draw=draw;
        this.gateway=gateway;
        items=new Items(draw);
    }

    public void render(State s, Matrix4fc base, BlockEntityBatch input) {
        for (int slot=0; slot<s.itemSlots; slot++) {
            boolean local=input.item(slot,mesh);
            if (local && mesh.size()==0) continue;
            int facing=(s.itemDirection + slot) & 3;
            pose.set(base).translate(.5f,.44921875f,.5f)
                    .rotate(turn.rotationY((-90f*facing)*((float)Math.PI/180)))
                    .rotate(turn.rotationX((float)Math.PI/2))
                    .translate(-.3125f,-.3125f,0);
            if (local) {
                items.mounted(mesh,pose,.375f,Slot.ITEMS,s.light,0,s.damageTexture);
            } else {
                pose.scale(.375f);
                draw.endShared();
                gateway.beforeObject();
                try { input.itemExtension(s,base,pose); }
                finally { gateway.returned(); }
            }
        }
    }
}

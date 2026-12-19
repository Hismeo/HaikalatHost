package com.haikalat.host.renderer.blockentity;

import com.haikalat.host.renderer.api.input.BlockEntityBatch;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.blockentity.render.Banners;
import com.haikalat.host.renderer.blockentity.render.Beacons;
import com.haikalat.host.renderer.blockentity.render.Books;
import com.haikalat.host.renderer.blockentity.render.Campfires;
import com.haikalat.host.renderer.blockentity.render.Conduits;
import com.haikalat.host.renderer.blockentity.render.DecoratedPots;
import com.haikalat.host.renderer.blockentity.render.BlockModels;
import com.haikalat.host.renderer.blockentity.render.Chests;
import com.haikalat.host.renderer.blockentity.render.Signs;
import com.haikalat.host.renderer.blockentity.render.Skulls;
import com.haikalat.host.renderer.external.ExternalBarrier;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.model.WorldText;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.TerrainWorld;
import org.joml.Matrix4f;
import java.util.function.LongConsumer;

public final class BlockEntities implements LongConsumer {
    private final BlockEntityBatch.State state=new BlockEntityBatch.State();
    private final Campfires fires;
    private final Conduits conduits = new Conduits();
    private final Banners banners = new Banners();
    private final Books books = new Books();
    private final DecoratedPots pots = new DecoratedPots();
    private final Chests chests=new Chests();
    private final Skulls skulls = new Skulls();
    private final Signs signs=new Signs();
    private final Beacons beacons=new Beacons();
    private final BlockModels models=new BlockModels();
    private final Matrix4f base=new Matrix4f();
    private final ModelDraw draw;
    private final WorldText text;
    private final Frustum frustum;
    private final ExternalBarrier gateway;
    private boolean global, outlines;
    private FrameInput frame;
    private BlockEntityBatch input;

    public BlockEntities(ModelDraw draw,WorldText text,Frustum frustum,ExternalBarrier gateway) {
        this.draw=draw;
        this.fires=new Campfires(draw,gateway);
        this.text=text;
        this.frustum=frustum;
        this.gateway=gateway;
    }

    public boolean collect(FrameInput frame, TerrainWorld terrain, BlockEntityBatch input) {
        this.input=input;
        this.frame=frame;
        outlines=false;
        try {
            global=false;
            terrain.localEntities(this);
            global=true;
            terrain.globalEntities(this);
            return outlines;
        } finally {
            this.frame=null;
            this.input=null;
        }
    }

    @Override public void accept(long pos) {
        var s=state;
        if (!input.lookup(pos,global,s)) return;
        if (!BlockVisibility.visible(s,frame,frustum)) return;
        input.sample(s);
        outlines |= s.outline;
        base.translation((float)(s.x-frame.x()),(float)(s.y-frame.y()),(float)(s.z-frame.z()));
        switch (s.kind) {
            case EMPTY -> { }
            case ENCHANTING_TABLE, LECTERN -> books.render(draw,s,base,frame.tick());
            case SKULL -> skulls.render(draw,s,base);
            case CONDUIT -> conduits.render(draw,s,base,frame.tick());
            case CAMPFIRE -> fires.render(s,base,input);
            case BANNER -> banners.render(draw,s,base,frame.tick());
            case DECORATED_POT -> pots.render(draw,s,base,frame.tick());
            case CHEST -> chests.render(draw,s,base);
            case SIGN -> signs.render(draw,text,s,base);
            case BEACON -> beacons.render(draw,s,base);
            case BED, BELL, SHULKER_BOX -> models.render(draw,s,base);
            case EXTENSION -> {
                draw.endShared();
                gateway.beforeObject();
                try { input.extension(s,base); }
                finally { gateway.returned(); }
            }
        }
    }
}

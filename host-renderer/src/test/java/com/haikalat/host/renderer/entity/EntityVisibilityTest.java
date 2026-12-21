package com.haikalat.host.renderer.entity;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.Model;
import com.haikalat.host.renderer.api.asset.Part;
import com.haikalat.host.renderer.api.input.EntityBatch;
import com.haikalat.host.renderer.terrain.Inputs;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EntityVisibilityTest {
    @Test void checksTheSecondMeshAndSheepHeadDisplacementBeforeSkipping() {
        var row=new EntityBatch.Row();
        row.minX=row.minY=7;
        row.maxX=row.maxY=9;
        row.minZ=-25;
        row.maxZ=-23;
        var frame=Inputs.frame(8,8,8);
        var state=new EntityBatch.State();
        state.scale=state.textureScale=1;
        state.rig=EntityBatch.Rig.QUADRUPED;
        var body=new Model();
        var extra=new Model();
        var base=new Matrix4f().translation(0,0,-32);
        extra.body=new Part[]{new Part(Geometry.EMPTY,Model.NONE)};
        extra.body[0].x=7;
        assertTrue(EntityVisibility.contained(row,body,null,base,frame,0,0,-2,state));
        assertFalse(EntityVisibility.contained(row,body,extra,base,frame,0,0,-2,state));
        extra.bodyScale=.5f;
        assertTrue(EntityVisibility.contained(row,body,extra,base,frame,0,0,-2,state));
        state.rig=EntityBatch.Rig.SHEEP;
        extra.body=Model.NONE;
        body.head=new Part[]{new Part(Geometry.EMPTY,Model.NONE)};
        extra.head=new Part[]{new Part(Geometry.EMPTY,Model.NONE)};
        extra.head[0].x=5.8f;
        assertTrue(EntityVisibility.contained(row,body,extra,base,frame,0,0,-2,state));
        state.grazing=1;
        assertFalse(EntityVisibility.contained(row,body,extra,base,frame,0,0,-2,state));
        extra.head=Model.NONE;
        assertFalse(EntityVisibility.contained(row,body,extra,base,frame,0,0,-2,state));
    }

    @Test void extraTranslationsAndUnknownOrNonUniformScalesFailClosed() {
        var row=new EntityBatch.Row();
        row.minX=row.minY=7;
        row.maxX=row.maxY=9;
        row.minZ=-25;
        row.maxZ=-23;
        var frame=Inputs.frame(8,8,8);
        var state=new EntityBatch.State();
        state.scale=state.textureScale=1;
        var model=new Model();
        var base=new Matrix4f().translation(6.2f,0,-32);
        state.rig=EntityBatch.Rig.COD;
        assertTrue(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
        state.beached=true;
        assertFalse(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
        state.beached=false;
        state.rig=EntityBatch.Rig.SALMON;
        assertFalse(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
        state.rig=EntityBatch.Rig.SQUID;
        assertFalse(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
        state.rig=EntityBatch.Rig.CREEPER;
        assertTrue(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
        state.swelling=.1f;
        assertFalse(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
        state.rig=EntityBatch.Rig.SLIME;
        assertFalse(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
    }

    @Test void rotationOnlyBoundIncludesThePivotAndScaleBeforeAnimation() {
        var state=new EntityBatch.State();
        state.scale=state.textureScale=1;
        state.rig=EntityBatch.Rig.QUADRUPED;
        var row=new EntityBatch.Row();
        row.minX=row.minY=7;
        row.maxX=row.maxY=9;
        row.minZ=-25;
        row.maxZ=-23;
        var model=new Model();
        var frame=Inputs.frame(8,8,8);
        model.body=new Part[]{new Part(Geometry.EMPTY,Model.NONE)};
        model.body[0].x=1;
        var base=new Matrix4f().translation(0,0,-32);
        assertTrue(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
        state.scale=4;
        assertFalse(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
        state.scale=1;
        base.translate(5.5f,0,0);
        assertFalse(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
        base.translate(-5.5f,0,0);
        state.upsideDown=true;
        assertFalse(EntityVisibility.contained(row,model,base,frame,0,0,-2,state));
    }

    @Test void retainsForcedAndNonstandardBodies() {
        var row=new EntityBatch.Row();
        var state=new EntityBatch.State();
        state.rig=EntityBatch.Rig.ZOMBIE;
        row.range=EntityBatch.Range.DEFAULT;
        assertTrue(EntityVisibility.ordinary(row,state));
        state.outline=-1;
        assertFalse(EntityVisibility.ordinary(row,state));
        state.outline=0;
        state.customOutline=true;
        assertFalse(EntityVisibility.ordinary(row,state));
        state.customOutline=false;
        state.tether.attached=true;
        assertFalse(EntityVisibility.ordinary(row,state));
        state.tether.attached=false;
        row.noCull=true;
        assertFalse(EntityVisibility.ordinary(row,state));
        row.noCull=false;
        row.range=EntityBatch.Range.EXTERNAL;
        assertFalse(EntityVisibility.ordinary(row,state));
        row.range=EntityBatch.Range.DEFAULT;
        state.rig=EntityBatch.Rig.CUSTOM;
        assertFalse(EntityVisibility.ordinary(row,state));
    }

    @Test void boundsIncludeInflationAnimatedChildrenAndListenerPose() {
        var frame=Inputs.frame(8,8,8);
        var row=new EntityBatch.Row();
        row.minX=row.minY=7;
        row.maxX=row.maxY=9;
        row.minZ=-25;
        row.maxZ=-23;
        var model=new Model();
        float[] face=new float[Geometry.STRIDE];
        face[18]=2;
        var child=new Part(new Geometry(face),Model.NONE);
        var root=new Part(Geometry.EMPTY,new Part[]{child});
        model.body=new Part[]{root};
        var pose=new Matrix4f().translation(0,0,-32);
        assertTrue(EntityVisibility.contained(row,model,pose,frame,0,0,-2));
        row.maxZ=-16.25;
        assertFalse(EntityVisibility.contained(row,model,pose,frame,0,0,-2));
        row.maxZ=-23;
        root.sx=4;
        assertFalse(EntityVisibility.contained(row,model,pose,frame,0,0,-2));
        root.sx=1;
        child.y=7;
        assertFalse(EntityVisibility.contained(row,model,pose,frame,0,0,-2));
        child.y=0;
        pose.translate(6,0,0);
        assertFalse(EntityVisibility.contained(row,model,pose,frame,0,0,-2));
        pose.m30(Float.NaN);
        assertFalse(EntityVisibility.contained(row,model,pose,frame,0,0,-2));
    }
}

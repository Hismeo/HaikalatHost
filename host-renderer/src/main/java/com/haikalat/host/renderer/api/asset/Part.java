package com.haikalat.host.renderer.api.asset;

/** Stable hierarchy with borrowed pose channels. Never retained beyond the asset generation. */
public final class Part {
    public final Geometry mesh;
    public final Part[] children;
    public boolean visible=true, hidden;
    public float x,y,z,rx,ry,rz,sx=1,sy=1,sz=1;
    public Part(Geometry mesh, Part[] children) {
        this.mesh=mesh;
        this.children=children;
    }
}

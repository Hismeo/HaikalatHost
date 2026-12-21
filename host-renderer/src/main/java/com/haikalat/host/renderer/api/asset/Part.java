package com.haikalat.host.renderer.api.asset;

/** Stable hierarchy with borrowed pose channels. Never retained beyond the asset generation. */
public final class Part {
    public final Geometry mesh;
    public final Part[] children;
    public boolean visible=true, hidden;
    public float x,y,z,rx,ry,rz,sx=1,sy=1,sz=1;
    private float radius = -1;
    public Part(Geometry mesh, Part[] children) {
        this.mesh=mesh;
        this.children=children;
    }

    /** The mesh is fixed for the asset generation. Only compute bounds on an occlusion candidate. */
    public float meshRadius() {
        if (radius >= 0) return radius;
        float squared = 0;
        float[] data = mesh.data();
        for (int face=0; face<data.length; face+=Geometry.STRIDE) {
            for (int i=face+3; i<face+Geometry.STRIDE; i+=5) {
                float x=data[i], y=data[i+1], z=data[i+2];
                squared = Math.max(squared,x*x+y*y+z*z);
            }
        }
        return radius = (float)Math.sqrt(squared);
    }
}

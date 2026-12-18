package com.haikalat.host.renderer.api.asset;

/** Two root groups allow young animals to use different head and body scales. */
public final class Model {
    public static final Part[] NONE = new Part[0];
    public Part[] head=NONE, body=NONE;
    public float headScale=1,headY,headZ,bodyScale=1,bodyY;

    public void reset() {
        head=body=NONE;
        headScale=bodyScale=1;
        headY=headZ=bodyY=0;
    }
}

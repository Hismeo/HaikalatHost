package com.haikalat.host.renderer.api.input;

public interface WeatherInput {
    enum Fall { NONE, RAIN, SNOW }
    record Border(double minX, double minZ, double maxX, double maxZ, int rgb,
                  int bottom, int top, int texture, long timeMillis) {}
    Border border();
    boolean fancy();
    /** Row-major height map for one pass. The input owns no references after this call. */
    void heights(int x0,int z0,int side,int[] tops);
    Fall fall(int x,int cameraY,int z,int bottom);
    int light(int x, int y, int z);
    int rainTexture();
    int snowTexture();
}

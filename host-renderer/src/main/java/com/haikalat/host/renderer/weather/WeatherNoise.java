package com.haikalat.host.renderer.weather;

import java.util.Random;

/** The random sequence depends only on the signed 32-bit position seed. Reuse
 * the coefficients across frames. Never cache a height, biome, light or texture. */
final class WeatherNoise {
    private static final int SIZE=32*32;
    private final Random generator=new Random(0);
    private final int[] seeds=new int[SIZE];
    private final byte[] mode=new byte[SIZE];
    private final double[] u=new double[SIZE], v=new double[SIZE];
    private final float[] speed=new float[SIZE], drift=new float[SIZE];

    int sample(int x,int z,int seed,boolean snow) {
        int index=(x&31)|((z&31)<<5);
        byte type=(byte)(snow ? 2 : 1);
        if (mode[index]!=type || seeds[index]!=seed) {
            generator.setSeed(seed);
            if (snow) {
                u[index]=generator.nextDouble();
                speed[index]=(float)generator.nextGaussian();
                v[index]=generator.nextDouble();
                drift[index]=(float)generator.nextGaussian();
            } else speed[index]=3+generator.nextFloat();
            seeds[index]=seed;
            mode[index]=type;
        }
        return index;
    }

    float rainSpeed(int index) { return speed[index]; }
    float snowU(int index,float time) { return (float)(u[index]+time*.01*speed[index]); }
    float snowV(int index,float time) { return (float)(v[index]+time*drift[index]*.001); }
}

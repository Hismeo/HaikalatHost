package com.haikalat.host.minecraft.section;

import java.util.Arrays;

/**
 * Worker scratch for one resolver. Coordinates in the result volume address the 16-cube;
 * the raw samples also cover its horizontal blend margin. The high byte tags a generation.
 */
final class TintGrid {
    @FunctionalInterface
    interface Source { int color(int x, int y, int z); }

    private static final int RGB = 0xffffff;
    // 15 by 15 samples of one channel sum to at most 57375. Keep the
    // three exact sums in 16-bit lanes. Dividing early would change rounding.
    private static final long STAMP = 0xff00000000000000L;
    private final long[] sums = new long[4096];
    private int last, lastColor, count;
    private long stamp;
    private int[] samples = new int[0];
    private int originX, originY, originZ, radius, pitch, generation;

    void begin(int x, int y, int z, int radius) {
        this.originX=x;
        this.originY=y;
        this.originZ=z;
        this.radius=radius;
        pitch=16+2*radius;
        if (radius>=1 && radius<=7 && samples.length<pitch*pitch*16) {
            samples=new int[pitch*pitch*16];
        }
        generation+=1<<24;
        if (generation==0) {
            Arrays.fill(samples,0);
            Arrays.fill(sums,0);
            generation=1<<24;
        }
        stamp=(long)generation<<32;
        last=-1;
        count=(radius*2+1)*(radius*2+1);
    }

    int get(int x, int y, int z, Source source) {
        if (radius==0) return source.color(x,y,z);
        int dx=x-originX, dy=y-originY, dz=z-originZ;
        if (((dx|dy|dz)>>>4)!=0 || radius>7) return outside(x,y,z,source);
        int index=(dy<<8)|(dz<<4)|dx;
        if (index==last) return lastColor;
        long sum=sums[index];
        if ((sum&STAMP)!=stamp) {
            int start=(dy*pitch+dz)*pitch+dx;
            int width=2*radius+1;
            if (dx>0 && (sums[index-1]&STAMP)==stamp) {
                sum=sums[index-1];
                for (int oz=-radius;oz<=radius;oz++,start+=pitch) {
                    sum-=lanes(samples[start-1]);
                    sum+=sample(start+width-1,x+radius,y,z+oz,source);
                }
            } else if (dz>0 && (sums[index-16]&STAMP)==stamp) {
                sum=sums[index-16];
                int end=start+(width-1)*pitch;
                for (int ox=-radius;ox<=radius;ox++,start++,end++) {
                    sum-=lanes(samples[start-pitch]);
                    sum+=sample(end,x+ox,y,z+radius,source);
                }
            } else {
                sum=stamp;
                for (int oz=-radius;oz<=radius;oz++,start+=pitch) {
                    int key=start;
                    for (int ox=-radius;ox<=radius;ox++) sum+=sample(key++,x+ox,y,z+oz,source);
                }
            }
            sums[index]=sum;
        }
        last=index;
        return lastColor=((int)(sum>>>32)&65535)/count<<16 |
                         ((int)(sum>>>16)&65535)/count<<8 | ((int)sum&65535)/count;
    }

    private long sample(int key,int x,int y,int z,Source source) {
        int sample=samples[key];
        if ((sample&~RGB)!=generation) samples[key]=sample=generation|(source.color(x,y,z)&RGB);
        return lanes(sample);
    }

    private static long lanes(int color) {
        return (color&0xff0000L)<<16 | (color&0xff00L)<<8 | color&255L;
    }

    private int outside(int x,int y,int z,Source source) {
        // External models may request arbitrary positions or a wider blend radius.
        int red=0, green=0, blue=0;
        for (int oz=-radius;oz<=radius;oz++) {
            for (int ox=-radius;ox<=radius;ox++) {
                int sample=source.color(x+ox,y,z+oz);
                red+=(sample>>>16)&255;
                green+=(sample>>>8)&255;
                blue+=sample&255;
            }
        }
        return (red/count)<<16 | (green/count)<<8 | blue/count;
    }
}

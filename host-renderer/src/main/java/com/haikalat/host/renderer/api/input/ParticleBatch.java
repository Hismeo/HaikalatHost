package com.haikalat.host.renderer.api.input;

/** Quads are valid only during accept. Queue iteration and simulation remain with the producer. */
public interface ParticleBatch {
    enum Pass { OPAQUE, TRANSPARENT, ALL }
    enum Facing { CAMERA, Y_AXIS, SHRIEK, VIBRATION }
    enum Color { CONSTANT, TRANSITION, LIFETIME, FLASH }
    enum Size { FIXED, GROW, SHRIEK, FLASH, FLAME, LAVA, PORTAL, REVERSE, MARKER }
    enum Light { SAMPLE, GLOW, LAVA, PORTAL, FULL, BLOCK, CUSTOM }

    final class Quad {
        public double x0,y0,z0,x,y,z;
        public float oldRoll,roll,red,green,blue,alpha,size,u0,v0,u1,v1;
        public int light,texture;
        public int age, lifetime, delay;
        public boolean twinkle;
        public Size sizing=Size.FIXED;
        public Light lighting=Light.SAMPLE;
        public float oldYaw, yaw, oldPitch, pitch;
        public float startAlpha, endAlpha, startTime, endTime;
        public float endRed, endGreen, endBlue;
        public Color color = Color.CONSTANT;
        public boolean blend;
        public Facing facing;
    }

    interface Sink {
        boolean visible(double x0,double y0,double z0,double x1,double y1,double z1);
        /** Resolve the actual size once, before sampling color, UVs and lighting. */
        boolean prepare(Quad quad);
        void accept(Quad quad);
        void beforeExtension();
        void afterExtension();
    }

    void visit(Pass pass, Sink sink);
}

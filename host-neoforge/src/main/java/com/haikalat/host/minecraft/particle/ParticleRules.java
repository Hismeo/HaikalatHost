package com.haikalat.host.minecraft.particle;

import com.haikalat.host.renderer.api.input.ParticleBatch.Light;
import com.haikalat.host.renderer.api.input.ParticleBatch.Size;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.*;

/** Resolve one description per class. The hot path never invokes a reflective method.
 * Unknown renderers and custom bounds keep their own ordering and visibility checks. */
record ParticleRules(Size size,Light light) {
    static final ParticleRules EXTERNAL=new ParticleRules(null,null);
    static final ClassValue<ParticleRules> TYPES=new ClassValue<>() {
        @Override protected ParticleRules computeValue(Class<?> type) {
            if (!type.getPackageName().equals("net.minecraft.client.particle")
                    || type.getModule()!=SingleQuadParticle.class.getModule()) return EXTERNAL;
            try {
                if (type.getMethod("getRenderBoundingBox",float.class).getDeclaringClass()!=SingleQuadParticle.class)
                    return EXTERNAL;
                var draw=type.getMethod("render",VertexConsumer.class, Camera.class,float.class).getDeclaringClass();
                if (draw!=SingleQuadParticle.class && draw!=FireworkParticles.SparkParticle.class
                        && draw!=FireworkParticles.OverlayParticle.class && draw!=DustColorTransitionParticle.class
                        && draw!=VibrationSignalParticle.class && draw!=ShriekParticle.class
                        && draw!=FlyTowardsPositionParticle.class) return EXTERNAL;
                var size=sizing(type.getMethod("getQuadSize",float.class).getDeclaringClass());
                if (size==null) return EXTERNAL;
                return new ParticleRules(size,lighting(type));
            } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
                return EXTERNAL;
            }
        }
    };

    private static Size sizing(Class<?> owner) {
        if (owner==SingleQuadParticle.class) return Size.FIXED;
        if (owner==BlockMarker.class) return Size.MARKER;
        if (owner==FlameParticle.class) return Size.FLAME;
        if (owner==LavaParticle.class) return Size.LAVA;
        if (owner==ShriekParticle.class) return Size.SHRIEK;
        if (owner==FireworkParticles.OverlayParticle.class) return Size.FLASH;
        if (owner==PortalParticle.class) return Size.PORTAL;
        if (owner==ReversePortalParticle.class) return Size.REVERSE;
        if (owner==BaseAshSmokeParticle.class || owner==CritParticle.class || owner==DragonBreathParticle.class
                || owner==DustParticleBase.class || owner==FallingDustParticle.class || owner==HeartParticle.class
                || owner==NoteParticle.class || owner==PlayerCloudParticle.class
                || owner==TrialSpawnerDetectionParticle.class) return Size.GROW;
        return null;
    }

    private static Light lighting(Class<?> type) {
        // The base implementation is protected. Walk up only to identify the override.
        for (Class<?> owner=type;owner!=Particle.class;owner=owner.getSuperclass()) {
            try {
                owner.getDeclaredMethod("getLightColor",float.class);
            } catch (NoSuchMethodException inherited) {
                continue;
            }
            if (owner==GlowParticle.class || owner==FlameParticle.class) return Light.GLOW;
            if (owner==LavaParticle.class) return Light.LAVA;
            if (owner==PortalParticle.class) return Light.PORTAL;
            if (owner==AttackSweepParticle.class || owner==GustParticle.class || owner==HugeExplosionParticle.class
                    || owner==SimpleAnimatedParticle.class) return Light.FULL;
            if (owner==FlyStraightTowardsParticle.class || owner==ShriekParticle.class
                    || owner==SculkChargeParticle.class || owner==SculkChargePopParticle.class
                    || owner==TrialSpawnerDetectionParticle.class || owner==VibrationSignalParticle.class)
                return Light.BLOCK;
            return Light.CUSTOM;
        }
        return Light.SAMPLE;
    }
}

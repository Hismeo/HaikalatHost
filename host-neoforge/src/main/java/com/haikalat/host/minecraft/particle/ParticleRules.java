package com.haikalat.host.minecraft.particle;

import com.haikalat.host.bootstrap.JetpackGuard;
import com.haikalat.host.bootstrap.ParticleGuard;
import com.haikalat.host.renderer.api.input.ParticleBatch.Light;
import com.haikalat.host.renderer.api.input.ParticleBatch.Size;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.*;

/** Resolve one description per class. The hot path never invokes a reflective method.
 * Unknown renderers and custom bounds keep their own ordering and visibility checks. */
record ParticleRules(Size size,Light light,boolean afterSpawn) {
    private ParticleRules(Size size,Light light) { this(size,light,false); }
    boolean draws(int age) { return !afterSpawn || age>0; }
    static final ParticleRules EXTERNAL=new ParticleRules(null,null);
    private static final ParticleRules SPRITE=new ParticleRules(Size.FIXED,Light.CUSTOM);
    static final ClassValue<ParticleRules> TYPES=new ClassValue<>() {
        @Override protected ParticleRules computeValue(Class<?> type) {
            try {
                if (!type.getPackageName().equals("net.minecraft.client.particle")
                        || type.getModule()!=SingleQuadParticle.class.getModule()) {
                    if (!ParticleGuard.stock()) return EXTERNAL;
                    if (type.getClassLoader()==SingleQuadParticle.class.getClassLoader()
                            && JetpackGuard.accepts(type.getName())) return mekanism(type);
                    return simpleSprite(type);
                }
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

    private static ParticleRules mekanism(Class<?> type) throws NoSuchMethodException {
        if (type.getMethod("getRenderBoundingBox",float.class).getDeclaringClass()!=SingleQuadParticle.class
                || type.getMethod("getFacingCameraMode").getDeclaringClass()!=SingleQuadParticle.class
                || type.getMethod("render",VertexConsumer.class,Camera.class,float.class).getDeclaringClass()!=type
                || type.getMethod("getLightColor",float.class).getDeclaringClass()!=type) return EXTERNAL;
        var size=type.getMethod("getQuadSize",float.class).getDeclaringClass();
        if (type.getSuperclass()==FlameParticle.class && size==FlameParticle.class)
            return new ParticleRules(Size.FLAME,Light.CUSTOM,true);
        // RadiationParticle reads the live gamma setting. Preserve its virtual getLightColor call.
        if (type.getSuperclass()==SmokeParticle.class && size==BaseAshSmokeParticle.class)
            return new ParticleRules(Size.GROW,Light.CUSTOM,true);
        return EXTERNAL;
    }

    // A mod can register its own simulation while inheriting the entire vanilla draw.
    // ParticleInput still requires a stock sheet and preserves the exact order of the queue.
    static ParticleRules simpleSprite(Class<?> type) {
        if (type.getSuperclass()!=TextureSheetParticle.class) return EXTERNAL;
        // A launch plugin could also have added a new override on the intermediate class.
        for (var method:TextureSheetParticle.class.getDeclaredMethods()) {
            switch (method.getName()) {
                case "render", "renderRotatedQuad", "getQuadSize", "getFacingCameraMode", "getRenderBoundingBox" -> {
                    return EXTERNAL;
                }
            }
        }
        for (var method:type.getDeclaredMethods()) {
            switch (method.getName()) {
                case "tick", "getRenderType" -> { }
                default -> { return EXTERNAL; }
            }
        }
        return SPRITE;
    }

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

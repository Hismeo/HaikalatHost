package com.haikalat.check.performance;

import com.haikalat.check.performance.mixin.ParticleAgeProbe;
import com.haikalat.check.performance.mixin.ParticleColorProbe;
import com.haikalat.check.performance.mixin.ParticleEngineProbe;
import com.haikalat.check.performance.mixin.ParticleSizeProbe;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Queue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.particles.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.gameevent.BlockPositionSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/** Replace ambient particles only for the single sampled frame. Both clients use the real providers. */
final class ParticleFixture {
    private static final Map<ParticleRenderType,Queue<Particle>> saved = new IdentityHashMap<>();
    // The pool also spawns client-side random water motes and drips. Use the same seven
    // real, repeatable particles in both reference and candidate during its readback.
    private static final boolean ENABLED=switch (System.getProperty("hostperf.scene","world")) {
        case "particles", "vehicles" -> true;
        default -> false;
    };
    private static boolean active;

    static void install() {
        if (!ENABLED) return;
        if (active) throw new IllegalStateException("Particle queues still borrowed");
        active=true;
        var game=Minecraft.getInstance();
        var engine=(ParticleEngineProbe)game.particleEngine;
        var queues=engine.hostperf$queues();
        saved.putAll(queues);
        queues.clear();
        var camera=game.gameRenderer.getMainCamera();
        var atlas=(TextureAtlas)game.getTextureManager().getTexture(TextureAtlas.LOCATION_PARTICLES);
        var texture=atlas.getSprite(ResourceLocation.withDefaultNamespace("flame"));
        var sprite=new SpriteSet() {
            public TextureAtlasSprite get(RandomSource random) { return texture; }
            public TextureAtlasSprite get(int age,int lifetime) { return texture; }
        };
        ParticleOptions[] options = {
                ParticleTypes.FLAME, ParticleTypes.ENCHANT, ParticleTypes.FIREWORK, ParticleTypes.FLASH,
                new DustColorTransitionOptions(new Vector3f(1,0,0),new Vector3f(0,0,1),1),
                new ShriekParticleOption(0),
                new VibrationParticleOption(new BlockPositionSource(camera.getBlockPosition().above(5)),20)
        };
        for (int i=0;i<options.length;i++) {
            double distance=i==3 ? 36 : 6;
            var pos=camera.getPosition().add(new Vec3(camera.getLookVector()).scale(distance))
                    .add(new Vec3(camera.getLeftVector()).scale((i-3)*1.48));
            var p=engine.hostperf$make(options[i],pos.x,pos.y,pos.z,0,0,0);
            if (!(p instanceof TextureSheetParticle tile)) throw new AssertionError("Missing particle provider "+options[i]);
            p.setLifetime(20);
            ((ParticleAgeProbe)p).hostperf$age(i==3 ? 2 : 10);
            ((ParticleSizeProbe)p).hostperf$size(i==5 ? 1.25f : .46f);
            p.setColor(.96f,.73f,.25f);
            if (p instanceof ParticleColorProbe dust) {
                dust.hostperf$from().set(1,0,0);
                dust.hostperf$to().set(0,0,1);
            }
            tile.pickSprite(sprite);
            queues.computeIfAbsent(p.getRenderType(),key->new ArrayDeque<>()).add(p);
        }
    }

    static void restore() {
        if (!ENABLED) return;
        if (!active) throw new IllegalStateException("Missing particle fixture");
        var queues=((ParticleEngineProbe)Minecraft.getInstance().particleEngine).hostperf$queues();
        int count=queues.values().stream().mapToInt(Queue::size).sum();
        queues.clear();
        queues.putAll(saved);
        saved.clear();
        active=false;
        if (count!=7) throw new IllegalStateException("Particle count "+count);
        System.out.println("HOSTPERF verified seven particle inputs");
    }

    private ParticleFixture() {}
}

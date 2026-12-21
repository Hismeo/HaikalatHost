package com.haikalat.host.minecraft.particle;

import com.haikalat.host.minecraft.model.TextureKeys;
import com.haikalat.host.minecraft.access.ParticleQueues;
import com.haikalat.host.minecraft.access.QuadAccess;
import com.haikalat.host.renderer.api.input.ParticleBatch;
import com.haikalat.host.diagnostics.DrawCoverage;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.DustColorTransitionParticle;
import net.minecraft.client.particle.FireworkParticles;
import net.minecraft.client.particle.FlyTowardsPositionParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.ShriekParticle;
import net.minecraft.client.particle.VibrationSignalParticle;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.world.inventory.InventoryMenu;
import java.util.ArrayList;
import static net.minecraft.client.particle.ParticleRenderType.*;

public final class ParticleInput implements ParticleBatch {
    private final Minecraft game;
    private final TextureKeys textures;
    private final Quad quad = new Quad();
    private final ParticleLight samples = new ParticleLight();
    private final ArrayList<Particle> extensions = new ArrayList<>();
    private Camera camera;
    private LightTexture light;
    private float tick;

    private final DrawCoverage.Category coverage;

    public ParticleInput(Minecraft game, TextureKeys textures, DrawCoverage.Category coverage) {
        this.game = game;
        this.textures = textures;
        this.coverage=coverage;
    }

    public void prepare(Camera camera, LightTexture light, float tick) {
        this.camera=camera;
        this.light=light;
        this.tick=tick;
    }

    public void release() {
        camera = null;
        light = null;
        extensions.clear();
        samples.invalidate();
    }

    @Override public void visit(Pass pass, Sink sink) {
        var queues = ((ParticleQueues)game.particleEngine).host$queues();
        for (var entry : queues.entrySet()) {
            var type = entry.getKey();
            var particles = entry.getValue();
            if (type == NO_RENDER || particles.isEmpty()
                    || (pass != Pass.ALL && type.isTranslucent() != (pass == Pass.TRANSPARENT))) continue;
            if (type != TERRAIN_SHEET && type != PARTICLE_SHEET_OPAQUE && type != PARTICLE_SHEET_TRANSLUCENT
                    && type != PARTICLE_SHEET_LIT) {
                for (var p : particles) if (visible(sink, p)) extensions.add(p);
                flushExtensions(sink, type);
                continue;
            }
            samples.invalidate();
            quad.texture = textures.key(type == TERRAIN_SHEET
                    ? InventoryMenu.BLOCK_ATLAS : TextureAtlas.LOCATION_PARTICLES);
            quad.blend = type == TERRAIN_SHEET || type == PARTICLE_SHEET_TRANSLUCENT;
            for (var particle : particles) {
                ParticleRules rules;
                if (particle instanceof SingleQuadParticle single
                        && (rules=ParticleRules.TYPES.get(single.getClass()))!=ParticleRules.EXTERNAL) {
                    var mode=single.getFacingCameraMode();
                    if (mode == SingleQuadParticle.FacingCameraMode.LOOKAT_XYZ || mode == SingleQuadParticle.FacingCameraMode.LOOKAT_Y) {
                        var access=(QuadAccess)single;
                        access.host$bounds(quad);
                        if (!rules.draws(quad.age)) continue;
                        quad.sizing=rules.size();
                        quad.lighting=rules.light();
                        if (!sink.prepare(quad)) continue;
                        if (!extensions.isEmpty()) flushExtensions(sink,type);
                        read(single,access,mode);
                        coverage.route(single.getClass(),true);
                        sink.accept(quad);
                        continue;
                    }
                }
                if (visible(sink,particle)) extensions.add(particle);
            }
            if (!extensions.isEmpty()) flushExtensions(sink,type);
        }
    }

    private void read(SingleQuadParticle particle,QuadAccess access,SingleQuadParticle.FacingCameraMode mode) {
        access.host$read(quad);
        quad.light=switch (quad.lighting) {
            case FULL, BLOCK -> 0;
            case CUSTOM -> access.host$light(tick);
            default -> samples.sample(game.level,quad.x,quad.y,quad.z);
        };
        quad.facing = mode == SingleQuadParticle.FacingCameraMode.LOOKAT_XYZ ? Facing.CAMERA : Facing.Y_AXIS;
        quad.color = Color.CONSTANT;
        quad.twinkle = false;
        if (particle instanceof FireworkParticles.SparkParticle spark) {
            quad.twinkle = spark.twinkle;
        } else if (particle instanceof FireworkParticles.OverlayParticle) {
            quad.color = Color.FLASH;
        } else if (particle instanceof DustColorTransitionParticle dust) {
            quad.color = Color.TRANSITION;
            quad.red = dust.fromColor.x;
            quad.green = dust.fromColor.y;
            quad.blue = dust.fromColor.z;
            quad.endRed = dust.toColor.x;
            quad.endGreen = dust.toColor.y;
            quad.endBlue = dust.toColor.z;
        } else if (particle instanceof FlyTowardsPositionParticle flyer) {
            var ramp = flyer.lifetimeAlpha;
            quad.color = Color.LIFETIME;
            quad.startAlpha = ramp.startAlpha();
            quad.endAlpha = ramp.endAlpha();
            quad.startTime = ramp.startAtNormalizedAge();
            quad.endTime = ramp.endAtNormalizedAge();
        } else if (particle instanceof ShriekParticle shriek) {
            quad.facing = Facing.SHRIEK;
            quad.delay = shriek.delay;
        } else if (particle instanceof VibrationSignalParticle signal) {
            quad.facing = Facing.VIBRATION;
            quad.oldYaw = signal.rotO;
            quad.yaw = signal.rot;
            quad.oldPitch = signal.pitchO;
            quad.pitch = signal.pitch;
        }
    }

    /** Preserve the position of unknown particles. One batch per contiguous run, never per sprite. */
    private void flushExtensions(Sink sink, ParticleRenderType type) {
        try {
            sink.beforeExtension();
            try {
                ParticleExtension.draw(game, camera, light, tick, coverage, type, extensions);
            } finally {
                sink.afterExtension();
            }
        } finally {
            extensions.clear();
            samples.invalidate();
        }
    }

    private boolean visible(Sink sink, Particle particle) {
        var box = particle.getRenderBoundingBox(tick);
        return sink.visible(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ);
    }
}

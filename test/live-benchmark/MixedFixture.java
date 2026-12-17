package com.haikalat.check.performance;

import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.Properties;
import java.util.UUID;

/** Fixed client view with real entities, particles and GUI draws. Only installed in mixed runs. */
final class MixedFixture {
    private static final int STANDS = 64, PARTICLES_PER_TICK = 24, PARTICLE_TICKS = 36;
    private static final String[] HUD_TEXT = {"Terrain", "Entities", "Particles", "Inventory", "Map", "Status"};
    private volatile View view;
    private int ticks, hudFrames, spawned;

    MixedFixture() {
        NeoForge.EVENT_BUS.addListener(this::particles);
        NeoForge.EVENT_BUS.addListener(this::hud);
    }

    Vec3 station(Vec3 saved) { return saved.add(0, 24, 0); }

    void prepare(MinecraftServer server, UUID playerId, Vec3 station, float yaw, float pitch) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null || player.level() != server.overworld()) throw new IllegalStateException("Missing mixed fixture player");
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        player.setDeltaMovement(Vec3.ZERO);
        player.connection.teleport(station.x, station.y, station.z, yaw, pitch);
        var forward = Vec3.directionFromRotation(pitch, yaw);
        var right = forward.cross(new Vec3(0, 1, 0)).normalize();
        View next = new View(station.add(0, player.getEyeHeight(), 0), forward, right, right.cross(forward));
        for (int i = 0; i < STANDS; i++) {
            Vec3 pos = next.point(8 + i / 32 * 3, (i % 8 - 3.5) * 0.9, (i / 8 % 4 - 1.5) * 0.9);
            var stand = new ArmorStand(server.overworld(), pos.x, pos.y - 1, pos.z);
            stand.setNoGravity(true);
            stand.setShowArms(true);
            stand.setNoBasePlate(true);
            stand.setYRot(yaw + 180);
            stand.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
            stand.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_PICKAXE));
            if (!server.overworld().addFreshEntity(stand)) throw new IllegalStateException("Failed to spawn an armor stand");
        }
        view = next;
    }

    private void particles(ClientTickEvent.Post event) {
        View current = view;
        var game = Minecraft.getInstance();
        if (current == null || game.level == null || game.player == null
                || game.player.getEyePosition().distanceToSqr(current.eye) > 0.25) return;
        int tick = ticks++;
        for (int i = 0; i < PARTICLES_PER_TICK; i++) {
            int cell = tick * PARTICLES_PER_TICK + i;
            Vec3 pos = current.point(5 + (cell % 7) * 0.24,
                    (cell % 23 - 11) * 0.21, (cell % 19 - 9) * 0.15);
            var particle = game.particleEngine.createParticle(ParticleTypes.FLAME, pos.x, pos.y, pos.z, 0, 0.006, 0);
            if (particle == null) throw new IllegalStateException("Flame provider rejected the fixture");
            particle.setLifetime(PARTICLE_TICKS);
            spawned++;
        }
    }

    private void hud(RenderGuiEvent.Post event) {
        if (view == null || Minecraft.getInstance().level == null) return;
        var graphics = event.getGuiGraphics();
        var font = Minecraft.getInstance().font;
        for (int i = 0; i < HUD_TEXT.length; i++) {
            int y = 5 + i * 13;
            graphics.fill(4, y, 104, y + 11, 0x80304850);
            graphics.drawString(font, HUD_TEXT[i], 8, y + 1, 0xffeeeeee, true);
        }
        hudFrames++;
    }

    void verify(Minecraft game, Properties info) {
        String entities = game.levelRenderer.getEntityStatistics();
        int rendered = Integer.parseInt(entities.substring("E: ".length(), entities.indexOf('/')));
        int particles = Integer.parseInt(game.particleEngine.countParticles());
        if (rendered < STANDS / 2 || particles < PARTICLES_PER_TICK * PARTICLE_TICKS / 2 || hudFrames == 0) {
            throw new IllegalStateException("Incomplete mixed fixture: " + entities + ", particles=" + particles + ", HUD=" + hudFrames);
        }
        info.setProperty("mixed.entities_rendered", Integer.toString(rendered));
        info.setProperty("mixed.particles_alive", Integer.toString(particles));
        info.setProperty("mixed.particles_spawned", Integer.toString(spawned));
        info.setProperty("mixed.hud_frames", Integer.toString(hudFrames));
    }

    private record View(Vec3 eye, Vec3 forward, Vec3 right, Vec3 up) {
        Vec3 point(double f, double r, double u) {
            return eye.add(forward.x * f + right.x * r + up.x * u,
                    forward.y * f + right.y * r + up.y * u, forward.z * f + right.z * r + up.z * u);
        }
    }
}

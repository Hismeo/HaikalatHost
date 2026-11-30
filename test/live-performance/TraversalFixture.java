package com.haikalat.check.performance;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** Scripted travel through ordinary client chunk streaming on a disposable copied save. */
final class TraversalFixture {
    private static final long SETTLE_NS = 2_000_000_000L;
    private static final long ENDPOINT_STABLE_NS = 3_000_000_000L;
    private static final double POSITION_TOLERANCE = 0.20;
    private final int stepsPerLeg = Integer.getInteger("hostperf.travelSteps", 64);
    private final int legs = Integer.getInteger("hostperf.travelLegs", 1);
    private final int steps = Math.multiplyExact(stepsPerLeg, legs);
    private final int stepBlocks = Integer.getInteger("hostperf.travelStepBlocks", 16);
    private final int intervalTicks = Integer.getInteger("hostperf.travelIntervalTicks", 6);
    private final double altitude = Integer.getInteger("hostperf.travelAltitude", 160);
    private final AtomicInteger loads = new AtomicInteger(), unloads = new AtomicInteger();
    private final StringBuilder endpoints = new StringBuilder("leg,endpoint,rendered_step,settled_elapsed_ns,"
            + "stable_start_epoch_ms,stable_end_epoch_ms,loaded_chunks,rendered_sections,client_chunk_loads,client_chunk_unloads\n");

    private UUID playerId;
    private Vec3 origin;
    private float yaw, pitch;
    private volatile boolean capturing;
    private volatile int sentSteps, renderedSteps;
    private volatile RuntimeException serverFailure;
    private int ticks, previousSendTick;
    private long finalStepRenderedAt, stableSince, stableEpochMs;
    private int stableChunks = -1, lastEndpointLoads, lastEndpointUnloads;

    TraversalFixture() {
        NeoForge.EVENT_BUS.addListener(this::serverTick);
        NeoForge.EVENT_BUS.addListener(this::loaded);
        NeoForge.EVENT_BUS.addListener(this::unloaded);
    }

    Vec3 startAt(Vec3 savedPosition) { return new Vec3(savedPosition.x, altitude, savedPosition.z); }

    void prepare(MinecraftServer server, UUID id, Vec3 start, float yaw, float pitch) {
        playerId = id;
        origin = start;
        this.yaw = yaw;
        this.pitch = pitch;
        ServerPlayer player = player(server);
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        move(player, 0);
    }

    private ServerPlayer player(MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayer(playerId);
        if (player == null || player.level() != server.overworld()) {
            throw new IllegalStateException("Traversal lost its integrated Overworld player");
        }
        return player;
    }

    private double targetX(int step) {
        if (step <= stepsPerLeg) return origin.x + (double) step * stepBlocks;
        int offset = step % (2 * stepsPerLeg);
        return origin.x + (double) Math.min(offset, 2 * stepsPerLeg - offset) * stepBlocks;
    }

    private void move(ServerPlayer player, int step) {
        player.setDeltaMovement(Vec3.ZERO);
        player.connection.teleport(targetX(step), origin.y, origin.z, yaw, pitch);
    }

    void assertHealthy() {
        if (serverFailure != null) throw new IllegalStateException("Traversal server failed", serverFailure);
    }

    boolean atOrigin(Minecraft game) { return game.player.position().distanceToSqr(origin) < POSITION_TOLERANCE * POSITION_TOLERANCE; }

    void start() { capturing = true; }

    private void serverTick(ServerTickEvent.Post event) {
        if (!capturing || sentSteps >= steps || serverFailure != null) return;
        ticks++;
        // Never skip a checkpoint under load: wait for the client to actually render the last step.
        if (renderedSteps != sentSteps || ticks - previousSendTick < intervalTicks) return;
        try {
            int next = sentSteps + 1;
            sentSteps = next; // Publish the expected coordinate before the acknowledgement can arrive.
            move(player(event.getServer()), next);
            previousSendTick = ticks;
        } catch (RuntimeException failure) {
            serverFailure = failure;
        }
    }

    void recordRenderedStep(Minecraft game, long now, long phaseStart) {
        assertHealthy();
        Vec3 actual = game.player.position();
        int pending = sentSteps;
        int seen = renderedSteps;
        if (Math.abs(actual.y - origin.y) > POSITION_TOLERANCE || Math.abs(actual.z - origin.z) > POSITION_TOLERANCE
                || Math.abs(actual.x - targetX(seen)) > POSITION_TOLERANCE && Math.abs(actual.x - targetX(pending)) > POSITION_TOLERANCE) {
            throw new IllegalStateException("Camera left the scripted route at " + actual);
        }
        if (pending != seen && Math.abs(actual.x - targetX(pending)) <= POSITION_TOLERANCE) {
            if (legs > 1 && pending % stepsPerLeg == 0 && !settledEndpoint(game, pending, now, phaseStart)) return;
            renderedSteps = pending;
            if (pending == steps) finalStepRenderedAt = now;
        }
    }

    /** Hold at the same camera until the client has rendered its footprint and counts have settled. */
    private boolean settledEndpoint(Minecraft game, int step, long now, long phaseStart) {
        int chunks = game.level.getChunkSource().getLoadedChunksCount();
        if (!game.levelRenderer.hasRenderedAllSections()) {
            stableChunks = -1;
            return false;
        }
        if (chunks != stableChunks) {
            stableChunks = chunks;
            stableSince = now;
            stableEpochMs = System.currentTimeMillis();
            return false;
        }
        if (now - stableSince < ENDPOINT_STABLE_NS) return false;
        int loaded = loads(), unloaded = unloads();
        if (loaded <= lastEndpointLoads || unloaded <= lastEndpointUnloads) {
            throw new IllegalStateException("Settled route leg did not load and unload client chunks: " + step);
        }
        int leg = step / stepsPerLeg;
        endpoints.append(leg).append(',').append((leg & 1) == 1 ? "east" : "origin").append(',')
                .append(step).append(',').append(now - phaseStart).append(',').append(stableEpochMs).append(',')
                .append(System.currentTimeMillis()).append(',').append(chunks).append(',')
                .append(game.levelRenderer.countRenderedSections()).append(',').append(loaded - lastEndpointLoads)
                .append(',').append(unloaded - lastEndpointUnloads).append('\n');
        lastEndpointLoads = loaded;
        lastEndpointUnloads = unloaded;
        stableChunks = -1;
        return true;
    }

    private void loaded(ChunkEvent.Load event) {
        if (capturing && event.getLevel() instanceof ClientLevel) loads.incrementAndGet();
    }

    private void unloaded(ChunkEvent.Unload event) {
        if (capturing && event.getLevel() instanceof ClientLevel) unloads.incrementAndGet();
    }

    boolean complete(long now) { return finalStepRenderedAt != 0 && (legs > 1 || now - finalStepRenderedAt >= SETTLE_NS); }
    int renderedSteps() { return renderedSteps; }
    int loads() { return loads.get(); }
    int unloads() { return unloads.get(); }

    void finish(Properties info) throws IOException {
        capturing = false;
        if (renderedSteps != steps || loads() == 0 || unloads() == 0) {
            throw new IllegalStateException("Traversal did not deliver the complete route and fresh client chunk load/unload evidence");
        }
        info.setProperty("traverse.steps", Integer.toString(renderedSteps));
        info.setProperty("traverse.legs", Integer.toString(legs));
        info.setProperty("traverse.steps_per_leg", Integer.toString(stepsPerLeg));
        if (legs > 1) Files.writeString(Path.of("route-legs.csv"), endpoints);
        info.setProperty("traverse.blocks", Long.toString((long) renderedSteps * stepBlocks));
        info.setProperty("traverse.min_interval_ticks", Integer.toString(intervalTicks));
        info.setProperty("traverse.client_chunk_loads", Integer.toString(loads()));
        info.setProperty("traverse.client_chunk_unloads", Integer.toString(unloads()));
    }
}

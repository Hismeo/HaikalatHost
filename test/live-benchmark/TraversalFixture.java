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
    private final int fullViewChunks;
    private final SectionTiming timing = Boolean.getBoolean("hostperf.sectionTiming") ? new SectionTiming() : null;
    private final MeshWorkers workers = timing == null ? null : new MeshWorkers();
    private final AtomicInteger loads = new AtomicInteger(), unloads = new AtomicInteger();
    private final StringBuilder samples = new StringBuilder(
            "step,elapsed_ns,loaded_chunks,rendered_sections,upload_queue_empty\n");
    private final StringBuilder endpoints = new StringBuilder("leg,endpoint,rendered_step,settled_elapsed_ns,"
            + "stable_start_epoch_ms,stable_end_epoch_ms,loaded_chunks,rendered_sections,client_chunk_loads,client_chunk_unloads,"
            + "arrived_elapsed_ns,stable_elapsed_ns,ready_checks,first_ready_elapsed_ns,hold_restarts\n");

    private UUID playerId;
    private Vec3 origin;
    private float yaw, pitch;
    private volatile boolean capturing;
    private volatile int sentSteps, renderedSteps;
    private volatile RuntimeException serverFailure;
    private int ticks, previousSendTick, lastSample;
    private long finalStepRenderedAt, stableSince, stableEpochMs, arrived, lastReady;
    private long firstReadyElapsed;
    private int holdRestarts;
    private int stableSections, stableLoads, stableUnloads, readyChecks;
    private int stableChunks = -1, lastEndpointLoads, lastEndpointUnloads;

    TraversalFixture(int fullViewChunks) {
        this.fullViewChunks = fullViewChunks;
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

    void start() {
        if (workers != null) workers.sample(0);
        capturing = true;
    }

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
            // Sample the first rendered frame at every waypoint, including the last one
            // before streaming settles. A faster run may simply be showing less terrain.
            if (pending != lastSample) {
                samples.append(pending).append(',').append(now - phaseStart).append(',')
                        .append(game.level.getChunkSource().getLoadedChunksCount()).append(',')
                        .append(game.levelRenderer.countRenderedSections()).append(',')
                        .append(game.levelRenderer.hasRenderedAllSections()).append('\n');
                lastSample = pending;
            }
            boolean endpoint = legs > 1 && pending % stepsPerLeg == 0;
            boolean settled = endpoint && settledEndpoint(game, pending, now, phaseStart);
            if (timing != null) timing.sample(game, pending, now, loads(), unloads(), endpoint, settled);
            if (endpoint && !settled) return;
            if (settled) {
                var sections=HostSections.active(game.levelRenderer);
                if (sections!=null) sections.stamp();
            }
            renderedSteps = pending;
            if (pending == steps) finalStepRenderedAt = now;
        } else if (timing != null && seen != 0 && seen % stepsPerLeg != 0) {
            timing.sample(game, seen, now, loads(), unloads(), false, false);
        }
    }

    /** Require a stationary full footprint and empty upload queue at each one-second checkpoint.
     * A single unrelated block update between checkpoints must not restart a three-second hold. */
    private boolean settledEndpoint(Minecraft game, int step, long now, long phaseStart) {
        if (arrived == 0) {
            arrived = now;
            firstReadyElapsed = -1;
            holdRestarts = 0;
        }
        int chunks = game.level.getChunkSource().getLoadedChunksCount();
        int loaded = loads(), unloaded = unloads();
        if (chunks == stableChunks && loaded == stableLoads && unloaded == stableUnloads
                && now - lastReady < ENDPOINT_STABLE_NS / 3) return false;
        int sections = game.levelRenderer.countRenderedSections();
        boolean ready = game.levelRenderer.hasRenderedAllSections();
        if (!ready || chunks < fullViewChunks || sections == 0 || chunks != stableChunks || sections != stableSections
                || loaded != stableLoads || unloaded != stableUnloads) {
            // A section becoming dirty at a later one-second sample restarts the
            // hold. Keep the original readiness observation independently.
            if (stableChunks >= 0) holdRestarts++;
            stableChunks = -1;
            if (!ready || chunks < fullViewChunks || sections == 0) return false;
            if (firstReadyElapsed < 0) firstReadyElapsed = now - phaseStart;
            stableChunks = chunks;
            stableSections = sections;
            stableLoads = loaded;
            stableUnloads = unloaded;
            readyChecks = 1;
            lastReady = stableSince = now;
            stableEpochMs = System.currentTimeMillis();
            return false;
        }
        lastReady = now;
        if (++readyChecks < 4) return false;
        if (loaded <= lastEndpointLoads || unloaded <= lastEndpointUnloads) {
            throw new IllegalStateException("Settled route leg did not load and unload client chunks: " + step);
        }
        int leg = step / stepsPerLeg;
        endpoints.append(leg).append(',').append((leg & 1) == 1 ? "east" : "origin").append(',')
                .append(step).append(',').append(now - phaseStart).append(',').append(stableEpochMs).append(',')
                .append(System.currentTimeMillis()).append(',').append(chunks).append(',')
                .append(sections).append(',').append(loaded - lastEndpointLoads)
                .append(',').append(unloaded - lastEndpointUnloads).append(',').append(arrived - phaseStart)
                .append(',').append(stableSince - phaseStart).append(',').append(readyChecks)
                .append(',').append(firstReadyElapsed).append(',').append(holdRestarts).append('\n');
        if (workers != null) workers.sample(leg);
        lastEndpointLoads = loaded;
        lastEndpointUnloads = unloaded;
        stableChunks = -1;
        arrived = 0;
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
        info.setProperty("traverse.full_view_chunks", Integer.toString(fullViewChunks));
        Files.writeString(Path.of("route-steps.csv"), samples);
        if (timing != null) {
            timing.save();
            workers.save(info);
        }
        if (legs > 1) Files.writeString(Path.of("route-legs.csv"), endpoints);
        info.setProperty("traverse.blocks", Long.toString((long) renderedSteps * stepBlocks));
        info.setProperty("traverse.min_interval_ticks", Integer.toString(intervalTicks));
        info.setProperty("traverse.client_chunk_loads", Integer.toString(loads()));
        info.setProperty("traverse.client_chunk_unloads", Integer.toString(unloads()));
    }
}

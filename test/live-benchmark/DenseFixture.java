package com.haikalat.check.performance;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/** A deterministic high-vertex scene baked by the game in the probe's private save copy. */
final class DenseFixture {
    private static final int SIDE = 80, HEIGHT = 16, BOTTOM = 168;
    static final int BLOCKS = SIDE * SIDE * HEIGHT / 2;
    private final BlockState[] palette = {
            Blocks.STONE.defaultBlockState(), Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
            Blocks.GLASS.defaultBlockState(), Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState()
    };
    private int startX, startZ;
    private boolean verified;

    Vec3 station(Vec3 saved) {
        startX = (int) Math.floor(saved.x) - SIDE / 2;
        startZ = (int) Math.floor(saved.z) - SIDE / 2;
        return new Vec3(saved.x, BOTTOM + HEIGHT + 12, saved.z);
    }

    void prepare(MinecraftServer server, UUID playerId, Vec3 station, float yaw, float pitch) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null || player.level() != server.overworld()) throw new IllegalStateException("Missing dense fixture player");
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        player.setDeltaMovement(Vec3.ZERO);
        player.connection.teleport(station.x, station.y, station.z, yaw, pitch);
        var pos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < HEIGHT; y++) {
            for (int z = 0; z < SIDE; z++) {
                for (int x = 0; x < SIDE; x++) {
                    server.overworld().setBlock(pos.set(startX + x, BOTTOM + y, startZ + z), state(x, y, z),
                            Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            }
        }
    }

    private BlockState state(int x, int y, int z) {
        return ((x + y + z) & 1) == 0 ? palette[(x + 2 * y) & 3] : Blocks.AIR.defaultBlockState();
    }

    boolean ready(Minecraft game, Vec3 station) {
        if (verified) return true;
        if (game.player.position().distanceToSqr(station) > 0.04) return false;
        var pos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < HEIGHT; y++) {
            for (int z = 0; z < SIDE; z++) {
                for (int x = 0; x < SIDE; x++) {
                    if (game.level.getBlockState(pos.set(startX + x, BOTTOM + y, startZ + z)) != state(x, y, z)) return false;
                }
            }
        }
        verified = true;
        return true;
    }
}

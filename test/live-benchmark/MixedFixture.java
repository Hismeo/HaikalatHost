package com.haikalat.check.performance;

import com.google.common.collect.ImmutableList;
import com.haikalat.check.performance.mixin.SamplerMapAccessor;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Axis;
import it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Properties;
import java.util.UUID;

/** Fixed client view with real entities, particles and GUI draws. Only installed in mixed runs. */
final class MixedFixture {
    private static final int STANDS = 64, PARTICLES_PER_TICK = 24, PARTICLE_TICKS = 36;
    private static final String[] HUD_TEXT = {"Terrain", "Entities", "Particles", "Inventory", "Map", "Status"};
    private volatile View view;
    private int ticks, hudFrames, spawned, checkedBytes;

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

    void verifyQuads(Minecraft game, Properties info) {
        if (checkedBytes > 0) return;
        verifySamplers(game, info);
        verifyModelParts(info);
        verifyParticleQuads(game, info);
        verifyImmediateSort(info);
        var items = game.getItemRenderer();
        var pose = new PoseStack();
        pose.translate(0.25, -0.125, 0.5);
        pose.mulPose(Axis.YP.rotationDegrees(37));
        pose.scale(0.75F, 1.25F, 0.5F);
        for (var item : new ItemStack[]{new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.LEATHER_HELMET)}) {
            var model = items.getModel(item, game.level, game.player, 42);
            var quads = new ArrayList<BakedQuad>(model.getQuads(null, null, RandomSource.create(42)));
            for (var direction : Direction.values()) quads.addAll(model.getQuads(null, direction, RandomSource.create(42)));
            if (Boolean.getBoolean("haikalathost.itemStream") && !quads.isEmpty()) {
                // Combine varying alpha, unsigned baked lights and a zero normal after a nonzero one.
                // Keep a custom subclass in the same list to force the interleaved external path.
                var source = quads.getFirst();
                var words = source.getVertices().clone();
                for (int i = 0; i < 4; i++) {
                    words[8 * i + 3] = 0x001133dd + i * 0x55121d04;
                    words[8 * i + 6] = (i % 2 == 0 ? 0x80100001 : 0x0010fff0);
                    words[8 * i + 7] = i == 0 ? 0x007f8801 : i == 2 ? 0x00ee3170 : 0;
                }
                quads.addFirst(new BakedQuad(words, source.getTintIndex(), source.getDirection(), source.getSprite(), true));
                quads.add(1, new BakedQuad(words.clone(), -1, source.getDirection(), source.getSprite(), false) {});
            }
            try (var expectedStorage = new ByteBufferBuilder(8192); var testedStorage = new ByteBufferBuilder(8192)) {
                // The subclass follows the original overload even when the Host item hook is active.
                var expected = new BufferBuilder(expectedStorage, VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY) {};
                var tested = new BufferBuilder(testedStorage, VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
                for (int level : new int[]{1, 11, 4}) {
                    int light = LightTexture.pack(level, 15 - level);
                    int overlay = OverlayTexture.pack(level, 10);
                    items.renderQuadList(pose, expected, quads, item, light, overlay);
                    items.renderQuadList(pose, tested, quads, item, light, overlay);
                }
                checkedBytes += compareAttributes(expected, tested, "item " + item);
            }
        }
        info.setProperty("mixed.item_quad_bytes", Integer.toString(checkedBytes));
    }

    /** Change the actual texture inputs twice, including slots not active in this shader.
     * No draw or apply occurs while the test values are installed. */
    private static void verifySamplers(Minecraft game, Properties info) {
        var shader = GameRenderer.getRendertypeSolidShader();
        var bindings = ((SamplerMapAccessor) shader).hostperf$samplers();
        var original = new HashMap<>(bindings);
        int[] units = new int[12];
        for (int i = 0; i < units.length; i++) units[i] = RenderSystem.getShaderTexture(i);
        try {
            for (int round = 0; round < 2; round++) {
                for (int i = 0; i < units.length; i++) RenderSystem.setShaderTexture(i, 1000 + round * 100 + i);
                shader.setDefaultUniforms(VertexFormat.Mode.QUADS, RenderSystem.getModelViewMatrix(),
                        RenderSystem.getProjectionMatrix(), game.getWindow());
                for (int i = 0; i < units.length; i++) {
                    if (!Integer.valueOf(1000 + round * 100 + i).equals(bindings.get("Sampler" + i))) {
                        throw new IllegalStateException("Stale sampler " + i + " in round " + round);
                    }
                }
            }
            info.setProperty("mixed.sampler_bindings", "24");
        } finally {
            for (int i = 0; i < units.length; i++) RenderSystem.setShaderTexture(i, units[i]);
            bindings.clear();
            bindings.putAll(original);
            shader.markDirty();
        }
    }

    private static int compareAttributes(BufferBuilder expected, BufferBuilder tested, String label) {
        int bytes = 0;
        try (var reference = expected.buildOrThrow(); var sample = tested.buildOrThrow()) {
            var state = sample.drawState();
            var actual = sample.vertexBuffer();
            var original = reference.vertexBuffer();
            var format = state.format();
            int stride = format.getVertexSize();
            if (!reference.drawState().equals(state) || actual.remaining() != original.remaining()
                    || actual.remaining() != state.vertexCount() * stride) {
                throw new IllegalStateException(label + " draw state differs: " + reference.drawState() + " versus " + state);
            }
            // BufferBuilder leaves NEW_ENTITY's padding uninitialized.
            for (var element : format.getElements()) {
                int offset = format.getOffset(element);
                for (int vertex = 0; vertex < state.vertexCount(); vertex++) {
                    int start = vertex * stride + offset;
                    for (int i = 0; i < element.byteSize(); i++) {
                        int index = start + i;
                        if (original.get(original.position() + index) != actual.get(actual.position() + index)) {
                            throw new IllegalStateException(label + " differs at vertex " + vertex
                                    + ", attribute " + format.getElementName(element) + ", byte " + i);
                        }
                    }
                    bytes += element.byteSize();
                }
            }
        }
        return bytes;
    }

    private static void verifyModelParts(Properties info) {
        var cube = new ModelPart.Cube(0, 0, -1, -2, -3, 2, 4, 6, 0, 0, 0, false, 32, 32, EnumSet.allOf(Direction.class));
        var leaf = new ModelPart(ImmutableList.of(cube), new Object2ObjectArrayMap<>());
        var half = new ModelPart.Cube(4, 3, -1.25F, -2, -3, 2, 4, 6, .125F, 0, .25F, true, 32, 64,
                EnumSet.of(Direction.DOWN, Direction.EAST, Direction.NORTH));
        var captured = new ArrayList<PoseStack.Pose>();
        var custom = new ModelPart.Cube(0, 0, -1, -2, -3, 2, 4, 6, 0, 0, 0, false, 32, 32, EnumSet.allOf(Direction.class)) {
            @Override public void compile(PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay, int color) {
                captured.add(pose);
            }
        };
        var observer = new ModelPart(ImmutableList.of(custom), new Object2ObjectArrayMap<>());
        var stack = new PoseStack();
        var base = stack.last();
        try (var referenceStorage = new ByteBufferBuilder(16384); var storage = new ByteBufferBuilder(36)) {
            var expected = new BufferBuilder(referenceStorage, VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY) {};
            var tested = new BufferBuilder(storage, VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
            for (int i = 0; i < 8; i++) {
                stack.pushPose();
                stack.translate(i * 0.25F, -i, i + 1);
                stack.mulPose(Axis.ZP.rotationDegrees(i * 7));
                if ((i & 1) != 0) stack.scale(1.5F, 0.75F, -0.5F);
                var parent = stack.last();
                var saved = parent.copy();
                leaf.xRot = 0.125F * i;
                leaf.yRot = -0.25F * i;
                leaf.zScale = i % 3 == 2 ? 0.25F : 1F;
                leaf.render(stack, expected, i, 31 - i, 0xff223344 + i);
                leaf.render(stack, tested, i, 31 - i, 0xff223344 + i);
                // Reallocation, mirrored faces, varying alpha, followed by a conventional quad.
                // The original builder must still see an ordinary completed vertex.
                for (var sink : new BufferBuilder[]{expected, tested}) {
                    half.compile(parent, sink, 0xfffe0030, 0x000f0002, 0x502211cc + (i << 24));
                    for (int j = 0; j < 4; j++) {
                        sink.addVertex(i, j, 0, 0xdd112233, .125F, .75F, 35, 453, .5F, -.5F, .75F);
                    }
                }
                observer.render(stack, tested, i, 31 - i, -1);
                leaf.visit(stack, (pose, path, index, part) -> captured.add(pose));
                if (parent != stack.last() || !parent.pose().equals(saved.pose()) || !parent.normal().equals(saved.normal())) {
                    throw new IllegalStateException("Leaf render mutated the caller's pose");
                }
                stack.popPose();
            }
            if (stack.last() != base || !stack.clear()) throw new IllegalStateException("Unbalanced model transform stack");
            // The Host specifically promises not to recycle a pose observed by another mod.
            // A standalone opponent may recycle those objects after the visitor returns.
            boolean independentPoses = captured.size() == 16 && captured.stream().distinct().count() == 16
                    && captured.getFirst().pose().m32() == 1F;
            info.setProperty("mixed.independent_poses", Boolean.toString(independentPoses));
            boolean standaloneSodium = Boolean.getBoolean("hostperf.expectSodium") && !Boolean.getBoolean("hostperf.expectHost");
            if (!independentPoses && !standaloneSodium) {
                throw new IllegalStateException("Model transform escaped into a visitor or custom cube");
            }
            info.setProperty("mixed.model_vertex_bytes", Integer.toString(compareAttributes(expected, tested, "model leaf")));
        }
    }

    /** The reference calls MeshData directly, outside the private BufferSource flush site. */
    private static void verifyImmediateSort(Properties info) {
        int[] bytes = {0};
        var format = DefaultVertexFormat.POSITION_COLOR;
        try (var original = new ByteBufferBuilder(1024); var candidate = new ByteBufferBuilder(1024)) {
            var source = MultiBufferSource.immediate(candidate);
            int batch = 0;
            for (int quads : new int[]{31, 20, 20, 2816, 2816, 2816, 16_384}) {
                var expected = new BufferBuilder(original, VertexFormat.Mode.QUADS, format);
                var type = new RenderType("hostperf_sort", format, VertexFormat.Mode.QUADS, 1024,
                        false, true, () -> {}, () -> {}) {
                    @Override public void draw(MeshData actual) {
                        try (actual; var reference = expected.buildOrThrow()) {
                            reference.sortQuads(original, RenderSystem.getVertexSorting());
                            if (!actual.drawState().equals(reference.drawState()) || actual.indexBuffer() == null
                                    || !actual.indexBuffer().equals(reference.indexBuffer())) {
                                throw new IllegalStateException("Immediate index order differs for " + quads + " quads");
                            }
                            bytes[0] += actual.indexBuffer().remaining();
                        }
                    }
                };
                var tested = source.getBuffer(type);
                for (int i = 0; i < quads * 4; i++) {
                    int quad = i / 4;
                    float x = quad % 13 - 6 + (i & 1), y = (i >> 1) & 1, z = quad % 17 - 8;
                    // Repeat one large batch, then change its final key to invalidate the old order.
                    if (batch == 5 && quad == quads - 1) z = -512;
                    expected.addVertex(x, y, z).setColor(-1);
                    tested.addVertex(x, y, z).setColor(-1);
                }
                source.endBatch(type);
                batch++;
            }
        }
        if (bytes[0] == 0) throw new IllegalStateException("No immediate batches submitted");
        info.setProperty("mixed.immediate_index_bytes", Integer.toString(bytes[0]));
    }

    private void verifyParticleQuads(Minecraft game, Properties info) {
        Camera camera = new Camera();
        int bytes = 0;
        var position = game.player.position();
        for (ParticleOptions options : new ParticleOptions[]{ParticleTypes.FLAME, ParticleTypes.SMOKE,
                ParticleTypes.END_ROD, DustParticleOptions.REDSTONE}) {
            var particle = game.particleEngine.createParticle(options, position.x, position.y, position.z, 0, 0.006, 0);
            if (particle == null) throw new IllegalStateException("Missing particle: " + options);
            try (var expectedStorage = new ByteBufferBuilder(1024); var testedStorage = new ByteBufferBuilder(24)) {
                // Use the same particle, so random lifetime, sprite, colour and size are identical.
                var expected = new BufferBuilder(expectedStorage, VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE) {};
                var tested = new BufferBuilder(testedStorage, VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE);
                for (float t : new float[]{0.0F, 0.625F, 0.25F, 1.0F}) {
                    camera.rotation().rotationXYZ(t, 0.75F - t, 2.0F * t);
                    particle.render(expected, camera, t);
                    particle.render(tested, camera, t);
                }
                try (var reference = expected.buildOrThrow(); var sample = tested.buildOrThrow()) {
                    int size = 16 * DefaultVertexFormat.PARTICLE.getVertexSize();
                    if (sample.vertexBuffer().remaining() != size || !sample.drawState().equals(reference.drawState())
                            || !sample.vertexBuffer().equals(reference.vertexBuffer())) {
                        throw new IllegalStateException("Billboard output differs: " + options);
                    }
                    bytes += size;
                }
            } finally {
                particle.remove();
            }
        }
        info.setProperty("mixed.particle_quad_bytes", Integer.toString(bytes));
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

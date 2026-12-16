package com.haikalat.host.integration;

import com.haikalat.host.frontend.scene.SectionAdmission;
import com.haikalat.host.renderer.terrain.NativeTerrainRenderer;
import com.haikalat.host.renderer.terrain.TerrainGeometry;
import com.haikalat.host.renderer.terrain.TerrainLayer;
import com.haikalat.host.resource.BorrowedTarget;
import com.haikalat.host.runtime.FrameCoordinator;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.client.Camera;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.joml.Matrix4fc;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** One installation per Minecraft LevelRenderer. Vanilla controls the enclosing render loop. */
public final class ClientRenderRuntime {
    public interface Access {
        ClientRenderRuntime haikalatHost$runtime();
    }

    private final FrameCoordinator frames = new FrameCoordinator(HostOptions.TERRAIN_STATS);

    private NativeTerrainRenderer terrain;
    private SectionAdmission admission;
    private long terrainWorldGeneration;
    private BorrowedTarget targetLease;
    private GraphicsStatus graphics;

    public void selectSections(SectionRenderDispatcher dispatcher, List<RenderSection> async) {
        if (!frames.canOwnStage() || frames.mainTarget() == null) return;
        if (async.isEmpty() && sectionsReady()) return;
        if (async.getClass() != ArrayList.class) {
            admission = null; // another renderer owns this list
            return;
        }
        if (admission == null) admission = new SectionAdmission(HostOptions.SECTION_BUDGET);
        admission.select((ArrayList<RenderSection>) async, dispatcher.getToBatchCount(), dispatcher.getToUpload(), section -> {
            if (section.getClass() != RenderSection.class || section.isDirtyFromPlayer()) return SectionAdmission.EXEMPT;
            var origin = section.getOrigin();
            return SectionAdmission.column(origin.getX() >> 4, origin.getZ() >> 4);
        });
    }

    public boolean sectionsReady() { return admission == null || !admission.hasDeferred(); }

    /** Uploads before the first admitted view, in callbacks or in a stale view stay with Blaze3D. */
    public boolean tryDirectUpload(TerrainGeometry geometry, ByteBuffer bytes, TerrainGeometry.VertexBinding binding) {
        return HostOptions.DIRECT_UPLOAD && (geometry.layer() == TerrainLayer.SOLID || HostOptions.VIRTUAL_OPAQUE)
                && terrain != null && frames.canOwnStage() && frames.mainTarget() != null
                && terrainWorldGeneration == frames.frameWorldGeneration() && terrain.tryDirectUpload(geometry, bytes, binding);
    }

    public ObjectListIterator<RenderSection> terrainIterator(Minecraft game, RenderType type,
                                                            ObjectListIterator<RenderSection> original,
                                                            double x, double y, double z) {
        if (!HostOptions.terrainEnabled() || !frames.canOwnStage() || frames.mainTarget() == null) return original;
        var layer = TerrainLayer.select(type, HostOptions.TERRAIN);
        if (layer == null) return original;
        if (terrain == null) {
            terrain = new NativeTerrainRenderer(frames, HostOptions.TERRAIN, HostOptions.TERRAIN_STATS,
                    HostOptions.EARLY_TERRAIN_FLUSH, HostOptions.NVIDIA_SYNC_DEBUG, HostOptions.TERRAIN_FACES,
                    HostOptions.ARENA, HostOptions.DIRECT_UPLOAD);
        }
        return terrain.wrap(game, layer, original, x, y, z);
    }

    public void skipEmptyTripwire(ObjectListIterator<RenderSection> sections) {
        if (terrain != null) terrain.skipEmptyTripwire(sections);
    }

    public void renderView(Minecraft game, Camera camera, Matrix4fc view, Matrix4fc projection, Runnable original) {
        if (!HostOptions.terrainEnabled() && !HostOptions.POST_GRAPH) {
            original.run();
            return;
        }
        checkPipeline(game);
        var window = game.getWindow();
        var target = game.getMainRenderTarget();
        if (targetLease == null || targetLease.identity() != target || !targetLease.isCurrent()) {
            targetLease = BorrowedTarget.tryCapture(target);
        }
        var position = camera.getPosition();
        if (!frames.begin(game.level, window.getWidth(), window.getHeight(),
                targetLease, position.x, position.y, position.z, view, projection)) {
            frames.external(original);
            return;
        }
        try {
            // A replaced world must not inherit GPU mirrors even if an adapter bypassed setLevel.
            if (terrainWorldGeneration != frames.frameWorldGeneration()) {
                closeTerrain();
                terrainWorldGeneration = frames.frameWorldGeneration();
            }
            original.run();
        } catch (RuntimeException | Error failure) {
            frames.abort();
            throw failure;
        }
        frames.finish();
    }

    public void external(Minecraft game, Runnable original) {
        frames.external(original);
        checkPipeline(game);
    }

    private void checkPipeline(Minecraft game) {
        GraphicsStatus current = game.options.graphicsMode().get();
        if (current != graphics) {
            frames.changePipeline();
            graphics = current;
        }
    }

    /** Flush before even an unknown pass changes bindings, clears its output or invokes suppliers. */
    public void beforePostPass() { frames.submit(); }

    /** Also handles standalone chains invoked after LevelRenderer has returned. */
    public boolean translatedPass(BooleanSupplier prepare, Runnable issue) {
        return frames.translatedPass(prepare, issue);
    }

    public void changeWorld(Object level, Runnable install) {
        if (!frames.changeWorld(level)) {
            install.run();
            return;
        }
        targetLease = null;
        if (!HostOptions.DIRECT_UPLOAD || terrain == null) {
            closeTerrain();
            install.run();
            return;
        }
        // Revoke old commands immediately. Vanilla releases the old ViewArea during setLevel.
        // Keep its VAOs readable until then and only materialize any survivors, even on failure.
        try (var previous = detachTerrain()) {
            frames.external(install);
        }
    }

    public void reload() {
        frames.reload();
        admission = null;
    }

    private void closeTerrain() {
        var previous = detachTerrain();
        if (previous != null) previous.close();
    }

    private NativeTerrainRenderer detachTerrain() {
        if (admission != null && HostOptions.TERRAIN_STATS) {
            LogUtils.getLogger().info("Haikalat section admission: {}", admission.summary());
        }
        admission = null;
        var previous = terrain;
        terrain = null;
        return previous;
    }

    public void close() {
        frames.close();
        targetLease = null;
        closeTerrain();
    }
}

package com.haikalat.host.runtime;

import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.device.ExecutionModel;
import com.kaleblangley.haikalat.core.device.RenderBackendKind;
import com.kaleblangley.haikalat.core.device.RenderDevice;
import com.kaleblangley.haikalat.core.device.ResourceBarrier;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.haikalat.host.runtime.FrameCoordinator.Owner.HOST_OWNED;
import static org.junit.jupiter.api.Assertions.*;

class FrameCoordinatorTest {
    @Test
    void countsIssuedPrefixesSeparatelyFromCallbacksAndResetsOnWorldReplacement() {
        var frames = new FrameCoordinator(true);
        var device = new FakeDevice();
        var world = new Object();
        assertTrue(begin(frames, world));
        frames.recordNative(device, () -> fail("empty prefix"), commands -> {});
        frames.external(() -> {});
        record(frames, device);
        frames.external(() -> {});
        record(frames, device);
        frames.submit();
        var counters = frames.boundaries();
        assertEquals(2, counters.submissions());
        assertEquals(2, counters.callbacks());
        assertEquals(1, counters.forcedSubmits());
        assertTrue(counters.handoffNs() >= 0 && counters.playbackNs() >= 0);
        frames.finish();
        assertTrue(begin(frames, world));
        assertEquals(counters, frames.boundaries());
        frames.finish();
        assertTrue(begin(frames, new Object()));
        assertEquals(new NativeView.Boundaries(0, 0, 0, 0, 0), frames.boundaries());
    }

    @Test
    void submitsAndRestoresBeforeExternalCodeAndBlocksReentry() {
        var frames = new FrameCoordinator();
        var device = new FakeDevice();
        Object world = new Object();
        assertTrue(begin(frames, world));
        long frame = frames.frameId();
        assertFalse(begin(frames, new Object()));
        assertEquals(frame, frames.frameId());

        frames.record(HOST_OWNED, device, () -> device.trace.add("restore"),
                commands -> commands.enableBlend(true));
        frames.external(() -> {
            assertFalse(frames.canOwnStage());
            assertThrows(IllegalStateException.class, () -> record(frames, device));
            device.trace.add("external");
        });
        assertEquals(List.of("invalidate", "submit", "restore", "invalidate", "external"), device.trace);
        assertTrue(frames.canOwnStage());
        frames.finish();
        assertThrows(IllegalStateException.class, frames::mainTarget);
    }

    @Test
    void discardsFailedRecordingAndNeverReplaysAfterDeviceFailure() {
        var frames = new FrameCoordinator();
        var device = new FakeDevice();
        Object world = new Object();
        assertTrue(begin(frames, world));
        var failed = new IllegalStateException("lost draw");
        assertSame(failed, assertThrows(IllegalStateException.class, () ->
                frames.record(HOST_OWNED, device, () -> fail("Unsubmitted recording touched host state"), commands -> {
                    commands.enableBlend(true);
                    throw failed;
                })));
        frames.submit();
        assertTrue(device.trace.isEmpty());
        device.failure = failed;
        record(frames, device);
        assertSame(failed, assertThrows(IllegalStateException.class, frames::submit));
        frames.submit();
        assertEquals(List.of("invalidate", "submit", "restore", "invalidate"), device.trace);
        assertFalse(frames.canOwnStage());
        assertThrows(IllegalStateException.class, () -> record(frames, device));
        frames.finish();
        assertTrue(begin(frames, world));
        assertTrue(frames.canOwnStage());
    }

    @Test
    void neverHandsOffAHalfRecordedOrRestoringPrefix() {
        var frames = new FrameCoordinator();
        var device = new FakeDevice();
        assertTrue(begin(frames, new Object()));
        Runnable illegalEntry = () -> {
            assertFalse(frames.canOwnStage());
            assertThrows(IllegalStateException.class, frames::submit);
            assertThrows(IllegalStateException.class, frames::finish);
            assertThrows(IllegalStateException.class, frames::reload);
            assertThrows(IllegalStateException.class, () -> frames.changeWorld(null));
            assertThrows(IllegalStateException.class, () -> frames.external(() -> fail("reentry")));
        };
        frames.recordTranslated(device, illegalEntry, commands -> {
            commands.enableBlend(true);
            illegalEntry.run();
            assertTrue(device.trace.isEmpty());
        });
        frames.external(() -> frames.external(() -> {
            assertFalse(frames.canOwnStage());
            assertThrows(IllegalStateException.class, frames::close);
            device.trace.add("external");
        }));
        assertTrue(frames.canOwnStage());
        assertEquals(List.of("invalidate", "submit", "invalidate", "external"), device.trace);
    }

    @Test
    void preservesTheFirstFailureAndNeverInvokesThePendingCallback() {
        var frames = new FrameCoordinator();
        var device = new FakeDevice();
        var primary = new IllegalStateException("submit");
        var secondary = new IllegalArgumentException("restore");
        device.failure = primary;
        assertTrue(begin(frames, new Object()));
        frames.recordNative(device, () -> { throw secondary; }, commands -> commands.enableBlend(true));
        assertSame(primary, assertThrows(IllegalStateException.class,
                () -> frames.external(() -> fail("Not safe to enter external code"))));
        assertArrayEquals(new Throwable[]{secondary}, primary.getSuppressed());
        assertFalse(frames.canOwnStage());
        assertEquals(List.of("invalidate", "submit", "invalidate"), device.trace);
    }

    @Test
    void worldIdentityAndRenderThreadConfineTheViewEvenWhenEventsAreMissing() throws Exception {
        var frames = new FrameCoordinator();
        assertTrue(begin(frames, new String("world")));
        long generation = frames.frameWorldGeneration();
        var thread = new java.util.concurrent.FutureTask<>(() -> {
            assertFalse(frames.canOwnStage());
            assertThrows(IllegalStateException.class, frames::submit);
            assertThrows(IllegalStateException.class, frames::frameId);
            return true;
        });
        Thread.startVirtualThread(thread);
        assertTrue(thread.get());
        frames.finish();
        assertTrue(begin(frames, new String("world")));
        assertEquals(generation + 1, frames.frameWorldGeneration());
        assertThrows(IllegalArgumentException.class, () -> frames.external(() -> { throw new IllegalArgumentException(); }));
        assertFalse(frames.canOwnStage());
        frames.close();
        frames.close();
        assertFalse(begin(frames, new Object()));
    }

    @Test
    void ordersTerrainCallbackAndPostAcrossPipelineChangesAndStandaloneChains() {
        var frames = new FrameCoordinator();
        var device = new FakeDevice();
        var world = new Object();
        Runnable mustStayExternal = () -> assertFalse(frames.translatedPass(
                () -> fail("unexpected preparation"), () -> fail("unexpected upload")));

        assertTrue(begin(frames, world));
        long pipeline = frames.framePipelineGeneration();
        record(frames, device);
        frames.external(() -> {
            device.trace.add("event");
            mustStayExternal.run();
        });
        assertFalse(frames.translatedPass(() -> false, () -> fail("unknown program consumed its quad")));
        assertTrue(frames.translatedPass(() -> {
            device.trace.add("prepare");
            mustStayExternal.run();
            return true;
        }, () -> {
            assertFalse(frames.canOwnStage());
            assertThrows(IllegalStateException.class, frames::changePipeline);
            assertThrows(IllegalStateException.class, () -> frames.external(() -> fail("reentry")));
            device.trace.add("graph");
        }));
        record(frames, device);
        frames.changePipeline();
        frames.submit();
        mustStayExternal.run();
        assertEquals(List.of("invalidate", "submit", "restore", "invalidate", "event", "prepare", "graph"), device.trace);
        frames.finish();

        assertTrue(begin(frames, world));
        assertEquals(pipeline + 1, frames.framePipelineGeneration());
        assertEquals(0, frames.frameReloadGeneration());
        var failure = new IllegalStateException("failed after quad upload");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> frames.translatedPass(() -> true, () -> { throw failure; })));
        assertFalse(frames.canOwnStage());
        mustStayExternal.run();
        frames.finish();
        assertTrue(frames.translatedPass(() -> true, () -> device.trace.add("standalone")));
        assertTrue(begin(frames, world));
        assertTrue(frames.canOwnStage());
        record(frames, device);
        frames.abort();
        assertEquals("standalone", device.trace.getLast());
        assertTrue(begin(frames, world));
        record(frames, device);
        frames.finish();
        frames.external(() -> {
            mustStayExternal.run();
            device.trace.add("after-level");
        });
        assertEquals(List.of("invalidate", "submit", "restore", "invalidate", "after-level"),
                device.trace.subList(device.trace.size() - 5, device.trace.size()));
        frames.close();
        mustStayExternal.run();
    }

    @Test
    void dropsUnsubmittedCommandsOnReloadOrWorldChange() {
        var frames = new FrameCoordinator();
        var device = new FakeDevice();
        Object first = new Object(), second = new Object();
        assertTrue(begin(frames, first));
        record(frames, device);
        frames.reload();
        assertFalse(frames.canOwnStage());
        frames.submit();
        frames.finish();
        assertTrue(begin(frames, first));
        assertEquals(1, frames.frameReloadGeneration());
        record(frames, device);
        frames.changeWorld(second);
        assertFalse(frames.canOwnStage());
        frames.submit();
        assertTrue(device.trace.isEmpty());
        frames.finish();
        assertTrue(begin(frames, second));
        assertTrue(frames.canOwnStage());
    }

    @Test
    void capturesMatricesBeforeCallerReusesThem() {
        var frame = new HostFrameContext();
        var source = new Matrix4f().translation(2, 5, 7);
        var projection = new Matrix4f().perspective(1, 1, 0.1f, 100);
        var expected = new Matrix4f(projection);
        frame.capture(1, 0, 0, 0, 64, 48, null, 0, 0, 0, source, projection);
        source.identity();
        projection.identity();
        assertEquals(new Matrix4f().translation(2, 5, 7), frame.copyView(new Matrix4f()));
        assertEquals(expected, frame.copyProjection(new Matrix4f()));
    }

    private static boolean begin(FrameCoordinator frames, Object world) {
        return frames.begin(world, 64, 48, null, 0, 0, 0, new Matrix4f(), new Matrix4f());
    }

    private static void record(FrameCoordinator frames, FakeDevice device) {
        frames.record(HOST_OWNED, device, () -> device.trace.add("restore"), commands -> commands.enableBlend(true));
    }

    private static final class FakeDevice implements RenderDevice {
        final List<String> trace = new ArrayList<>();
        RuntimeException failure;

        @Override public RenderBackendKind backendKind() { return RenderBackendKind.OPENGL; }
        @Override public ExecutionModel executionModel() { return ExecutionModel.IMMEDIATE; }
        @Override public CommandBuffer createCommandBuffer() { return new CommandBuffer(); }
        @Override public void invalidateState() { trace.add("invalidate"); }
        @Override public void transition(ResourceBarrier... barriers) { fail("Unexpected resource transition"); }

        @Override public void execute(CommandBuffer commands) {
            assertEquals(1, commands.commandCount());
            trace.add("submit");
            if (failure != null) throw failure;
        }
    }
}

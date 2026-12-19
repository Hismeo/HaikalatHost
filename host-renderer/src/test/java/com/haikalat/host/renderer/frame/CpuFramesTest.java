package com.haikalat.host.renderer.frame;

import com.haikalat.host.renderer.api.frame.CpuFrames;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import static org.junit.jupiter.api.Assertions.*;

class CpuFramesTest {
    private final CpuFrames<int[]> frames = new CpuFrames<>(() -> new int[1]);

    @Test void collectingNextFrameDoesNotMutateAnActiveReaderOrOverwriteUnreadWork() {
        long a = frames.acquire();
        frames.write(a)[0] = 17;
        assertThrows(IllegalStateException.class, () -> frames.read(a));
        frames.publish(a);
        assertThrows(IllegalStateException.class, () -> frames.write(a));
        var first = frames.read(a);
        long b = frames.acquire();
        frames.write(b)[0] = 42;
        frames.publish(b);
        assertThrows(IllegalStateException.class, frames::acquire);
        assertEquals(17, first[0]);
        frames.release(a);
        long c = frames.acquire();
        assertSame(first, frames.write(c));
        assertThrows(IllegalStateException.class, () -> frames.release(a));
        assertEquals(42, frames.read(b)[0]);
        frames.release(b);
        frames.release(c);
    }

    @Test void intervalsRequireConsumptionAndAStaleTicketCannotReleaseAReusedPage() {
        long a = frames.acquire();
        frames.publish(a);
        assertThrows(IllegalStateException.class, () -> frames.resume(a));
        var data = frames.read(a);
        assertThrows(IllegalStateException.class, () -> frames.read(a));
        assertSame(data, frames.resume(a));
        frames.publish(a);
        assertSame(data, frames.read(a));
        frames.release(a);
        assertThrows(IllegalStateException.class, () -> frames.release(a));
        long b = frames.acquire();
        assertNotEquals(CpuFrames.index(a), CpuFrames.index(b));
        frames.release(b);
    }

    @Test void foreignThreadsCannotAdvanceAFrame() throws Exception {
        long a = frames.acquire();
        var task = new FutureTask<>(() -> { frames.publish(a); return true; });
        Thread.ofPlatform().start(task);
        assertInstanceOf(IllegalStateException.class, assertThrows(ExecutionException.class, task::get).getCause());
        frames.publish(a);
        frames.release(a);
    }
}

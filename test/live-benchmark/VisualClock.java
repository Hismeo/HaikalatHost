package com.haikalat.check.performance;

import com.haikalat.check.performance.mixin.VisibleSectionsAccessor;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.util.TimeSource;

/** Freeze only the world interval for the deterministic scene fixtures. */
public final class VisualClock implements AutoCloseable {
    public static final boolean FIXED = !"world".equals(System.getProperty("hostperf.scene", "world"));
    private final VisibleSectionsAccessor access;
    private final int previous;
    private final TimeSource.NanoTimeSource clock = Util.timeSource;
    private final boolean border = "border".equals(System.getProperty("hostperf.scene"));
    public static final boolean OBJECTS = switch (System.getProperty("hostperf.scene", "world")) {
        case "objects", "poses", "actors", "creatures", "displays", "figures" -> true;
        default -> false;
    };
    private final long time = Minecraft.getInstance().level.getGameTime();

    public VisualClock(LevelRenderer renderer) {
        previous = renderer.getTicks();
        access = (VisibleSectionsAccessor) renderer;
        access.hostperf$ticks(100);
        if (OBJECTS) Minecraft.getInstance().level.setGameTime(100);
        if (border) {
            Thread owner = Thread.currentThread();
            long fixed = Math.floorDiv(clock.getAsLong(), 3_000_000_000L) * 3_000_000_000L + 750_000_000L;
            Util.timeSource = () -> Thread.currentThread() == owner ? fixed : clock.getAsLong();
        }
    }

    @Override public void close() {
        if (OBJECTS) Minecraft.getInstance().level.setGameTime(time);
        if (border) Util.timeSource = clock;
        access.hostperf$ticks(previous);
    }
}

package com.haikalat.host.renderer.terrain.lifecycle;

/** Keep the original operation's failure while settling all remaining owners. */
public final class TerrainFailures {
    private TerrainFailures() {}

    public static Throwable append(Throwable failure, Throwable next) {
        if (failure == null) return next;
        if (failure != next) failure.addSuppressed(next);
        return failure;
    }

    public static Throwable attempt(Throwable failure, Runnable cleanup) {
        try {
            cleanup.run();
            return failure;
        } catch (RuntimeException | Error error) {
            return append(failure,error);
        }
    }

    public static void rethrow(Throwable failure) {
        if (failure instanceof Error error) throw error;
        if (failure != null) throw (RuntimeException)failure;
    }
}

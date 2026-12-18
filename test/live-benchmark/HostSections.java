package com.haikalat.check.performance;

import java.lang.reflect.Method;
import java.util.function.Consumer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;

/**
 * Optional production API inspection. The same observer JAR must run unchanged on Vanilla,
 * Sodium, remake and reremake. Resolve the API once, only outside timing-critical loops.
 */
final class HostSections {
    record Row(int x, int y, int z, long publication, boolean dirty, int solid, int translucent, boolean renderable) {
        long key() { return BlockPos.asLong(x,y,z); }
    }
    private static final Method ENGINE = lookup();
    private static Access access;
    private final Object engine;

    private static Method lookup() {
        try { return LevelRenderer.class.getMethod("host$engine"); }
        catch (NoSuchMethodException absent) { return null; }
    }

    private record Access(Method inspect, Method signature, Method indexUpdates, Method stats, Method pending, Method builds,
                          Method readyToUpload, Method idleWorkers,
                          Method x, Method y, Method z, Method publication, Method dirty,
                          Method solid, Method translucent, Method renderable, Method copy, Method mark, Method timings,
                          Method sectionIndices, Method stamp) {
        private static Method optional(Class<?> type, String name, Class<?>... parameters) {
            try { return type.getMethod(name, parameters); }
            catch (NoSuchMethodException earlierRenderer) { return null; }
        }
        static Access link(Class<?> engine) throws ReflectiveOperationException {
            var row=Class.forName("com.haikalat.host.renderer.api.output.SectionView", false, engine.getClassLoader());
            var stats=engine.getMethod("stats");
            return new Access(engine.getMethod("inspect",Consumer.class),engine.getMethod("sectionSignature"),
                    engine.getMethod("indexUpdates"),stats,stats.getReturnType().getMethod("pending"),
                    stats.getReturnType().getMethod("builds"),engine.getMethod("readyToUpload"),engine.getMethod("idleWorkers"),
                    row.getMethod("x"),row.getMethod("y"),row.getMethod("z"),
                    row.getMethod("publication"),row.getMethod("dirty"),row.getMethod("solid"),
                    row.getMethod("translucent"),row.getMethod("renderable"),
                    optional(engine,"copySections",long[].class,long[].class,byte[].class),
                    optional(engine,"markSectionTimings"),optional(engine,"sectionTimings"),
                    optional(engine,"indexUpdates",int.class,int.class,int.class),optional(engine,"stampSectionTimings"));
        }
    }

    private HostSections(Object engine) { this.engine=engine; }

    record Edit(long publication, long patchedRows, long rebuilds, long uploads, long visibilityUpdates) {}

    static Edit editState(LevelRenderer renderer, BlockPos pos) {
        var host=active(renderer);
        if (host==null) return null;
        long[] revision={-1};
        host.visit(row -> {
            if (row.x()==(pos.getX()&~15) && row.y()==(pos.getY()&~15) && row.z()==(pos.getZ()&~15)) {
                if (row.dirty() || row.solid()==0) throw new AssertionError("Unsettled target section "+row);
                revision[0]=row.publication();
            }
        });
        if (revision[0]<0) throw new AssertionError("Edit outside the visible set at "+pos);
        var method=Access.optional(host.engine.getClass(),"diagnostics");
        if (method==null) return null;
        String text=(String)read(method,host.engine);
        long rows=-1, rebuilds=-1, uploads=-1, changes=-1;
        for (String field:text.split(" ")) {
            int eq=field.indexOf('=');
            if (eq<0) continue;
            switch (field.substring(0,eq)) {
                case "patchedRows" -> rows=Long.parseLong(field.substring(eq+1));
                case "tableRebuilds" -> rebuilds=Long.parseLong(field.substring(eq+1));
                case "uploads" -> uploads=Long.parseLong(field.substring(eq+1));
                case "visibilityUpdates" -> changes=Long.parseLong(field.substring(eq+1));
            }
        }
        if (rows<0 || rebuilds<0) return null;
        return new Edit(revision[0],rows,rebuilds,uploads,changes);
    }

    static HostSections active(LevelRenderer renderer) {
        if (ENGINE==null) return null;
        Object engine=read(ENGINE,renderer);
        if (engine==null) return null;
        try {
            if (access==null) access=Access.link(engine.getClass());
            return new HostSections(engine);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Host diagnostic contract is missing",error);
        }
    }

    private static Object read(Method method,Object owner,Object... args) {
        try { return method.invoke(owner,args); }
        catch (ReflectiveOperationException error) { throw new IllegalStateException("Probe failed at "+method,error); }
    }

    record Work(long callbacks, long handoffs, long submissions) {
        static Work sample(LevelRenderer renderer) {
            var host = HostSections.active(renderer);
            if (host == null) return new Work(0,0,0);
            Object snapshot = read(access.stats,host.engine);
            try {
                return new Work((long)read(snapshot.getClass().getMethod("callbacks"),snapshot),
                        (long)read(snapshot.getClass().getMethod("handoffs"),snapshot),
                        (long)read(snapshot.getClass().getMethod("submissions"),snapshot));
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("No world work counters",error);
            }
        }
    }

    long signature() { return (long)read(access.signature,engine); }
    long indexUpdates() { return (long)read(access.indexUpdates,engine); }
    boolean hasSectionIndices() { return access.sectionIndices!=null; }
    long indexUpdates(long origin) {
        return (long)read(access.sectionIndices,engine,BlockPos.getX(origin)>>4,
                BlockPos.getY(origin)>>4,BlockPos.getZ(origin)>>4);
    }
    int pending() { return (int)read(access.pending,read(access.stats,engine)); }
    int building() { return (int)read(access.builds,read(access.stats,engine)); }
    int uploads() { return (int)read(access.readyToUpload,engine); }
    int idle() { return (int)read(access.idleWorkers,engine); }

    boolean hasCopy() { return access.copy != null; }
    int copy(long[] keys, long[] versions, byte[] flags) {
        return (int)read(access.copy,engine,keys,versions,flags);
    }

    void mark() {
        if (access.mark != null) read(access.mark,engine);
    }

    void stamp() {
        if (access.stamp != null) read(access.stamp,engine);
    }

    void storeTimingWindow(java.util.Properties info, String phase) {
        if (access.mark == null || access.timings == null) return;
        String raw = ((String)read(access.timings, engine)).strip();
        for (String field : raw.split(" ")) {
            String[] entry = field.split("=", 2);
            info.setProperty(phase + ".section." + entry[0], Long.toString(Long.parseLong(entry[1])));
        }
    }

    void visit(Consumer<Row> target) {
        Consumer<Object> callback=o -> target.accept(new Row((int)read(access.x,o),(int)read(access.y,o),
                (int)read(access.z,o),(long)read(access.publication,o),(boolean)read(access.dirty,o),
                (int)read(access.solid,o),(int)read(access.translucent,o),(boolean)read(access.renderable,o)));
        read(access.inspect,engine,callback);
    }
}

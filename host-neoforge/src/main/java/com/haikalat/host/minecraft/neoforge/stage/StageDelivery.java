package com.haikalat.host.minecraft.neoforge.stage;

import com.haikalat.host.asm.bridge.GlDispatch;
import com.haikalat.host.asm.coverage.Subscribers;
import com.haikalat.host.minecraft.blaze3d.TextureBindings;
import com.mojang.logging.LogUtils;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.neoforged.bus.EventBus;
import net.neoforged.bus.GeneratedEventListener;
import net.neoforged.bus.ListenerList;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.EventListener;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Optional adapter for bus 8.0.5. Keep the native dispatcher, order, exceptions and listener snapshot.
 * The original registry is never mutated. Using the exact inspected array avoids racing a registration
 * between coverage verification and delivery. Ordinary installations use ClientHooks directly.
 */
final class StageDelivery {
    private final MethodHandle shutdown, check, dispatch;
    private final ListenerList list,geometry;
    private final Map<?, List<EventListener>> registry;
    private EventListener[] previous, guarded;
    private boolean disabled;

    static StageDelivery open() {
        if (!Boolean.getBoolean("haikalathost.asm") || NeoForge.EVENT_BUS.getClass() != EventBus.class) return null;
        try {
            if (!Subscribers.supported()) {
                LogUtils.getLogger().warn("Unrecognized event bus. Using normal event delivery");
                return null;
            }
            return new StageDelivery((EventBus)NeoForge.EVENT_BUS);
        } catch (Throwable error) {
            if (error instanceof VirtualMachineError fatal) throw fatal;
            LogUtils.getLogger().warn("ASM scope unavailable, using normal event delivery", error);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private StageDelivery(EventBus bus) throws Throwable {
        var lookup = MethodHandles.privateLookupIn(EventBus.class, MethodHandles.lookup());
        shutdown = lookup.findGetter(EventBus.class, "shutdown", boolean.class).bindTo(bus);
        check = lookup.findVirtual(EventBus.class, "doPostChecks", MethodType.methodType(void.class, Event.class)).bindTo(bus);
        dispatch = lookup.findVirtual(EventBus.class, "post",
                MethodType.methodType(Event.class, Event.class, EventListener[].class)).bindTo(bus);
        var listeners=lookup.findVirtual(EventBus.class,"getListenerList",MethodType.methodType(ListenerList.class,Class.class));
        list=(ListenerList)listeners.invoke(bus,RenderLevelStageEvent.class);
        geometry=(ListenerList)listeners.invoke(bus,AddSectionGeometryEvent.class);
        registry = (Map<?, List<EventListener>>) lookup.findGetter(EventBus.class, "listeners", ConcurrentHashMap.class).invoke(bus);
    }

    /** Empty sections cannot generate vertices without an extension. Dispatch
     * exactly the array inspected here. A later registration belongs to the
     * next event, just as with an ordinary synchronous post. */
    boolean finishAir(ClientLevel level,int x,int y,int z) {
        if (disabled) return false;
        var current=geometry.getListeners();
        if (current.length!=0) return false;
        post(new AddSectionGeometryEvent(new BlockPos(x<<4,y<<4,z<<4),level),current);
        return true;
    }

    EventListener[] prepare() {
        if (disabled) return null;
        try {
            var live = list.getListeners();
            if (live == previous) return guarded;
            boolean[] linked = Subscribers.proof(live, registry);
            var result = live.clone();
            int hits = 0;
            for (int i = 0; i < result.length; i++) {
                if (linked[i]) hits++;
                result[i] = new OrderedListener(live[i], linked[i]);
            }
            previous = live;
            guarded = hits == 0 ? null : result;
            LogUtils.getLogger().info("HaikalatHost ASM covered {} of {} stage listeners", hits, live.length);
            return guarded;
        } catch (RuntimeException | LinkageError error) {
            disabled = true;
            LogUtils.getLogger().warn("Cannot prove subscriber coverage", error);
            return null;
        }
    }

    void post(Event event, EventListener[] snapshot) {
        try {
            if ((boolean)shutdown.invokeExact()) return;
            check.invokeExact(event);
            Event ignored = (Event)dispatch.invokeExact(event, snapshot);
        } catch (RuntimeException | Error error) {
            throw error;
        } catch (Throwable failure) {
            // A dispatch that has started can never fall back to a second dispatch.
            throw new IllegalStateException("Stage delivery failed", failure);
        }
    }

    private static final class OrderedListener extends GeneratedEventListener {
        private final EventListener original;
        private final boolean verified;
        OrderedListener(EventListener original, boolean verified) {
            this.original = original;
            this.verified = verified;
        }
        @Override public void invoke(Event event) {
            GlDispatch.listener(verified);
            try { original.invoke(event); }
            finally { TextureBindings.synchronize(GlDispatch.returned()); }
        }
        @Override public String toString() { return original.toString(); }
    }
}

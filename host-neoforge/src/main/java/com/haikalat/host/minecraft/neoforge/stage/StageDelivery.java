package com.haikalat.host.minecraft.neoforge.stage;

import com.haikalat.host.asm.bridge.GlDispatch;
import com.haikalat.host.asm.coverage.Subscribers;
import com.haikalat.host.bootstrap.PlatformStageGuard;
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
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Optional adapter for bus 8.0.5. Keep the native dispatcher, order, exceptions and listener snapshot.
 * The original registry is never mutated. Using the exact inspected array avoids racing a registration
 * between coverage verification and delivery. Without the optional adapter, any unknown
 * subscriber restores the original ClientHooks dispatch for the whole event.
 */
public final class StageDelivery {
    private static final boolean ADAPTER = Boolean.getBoolean("haikalathost.asm");
    private final MethodHandle shutdown, check, dispatch;
    private final ListenerList list,geometry,layerPre,layerPost;
    private final ListenerList livingPre,livingPost,nameTag;
    private final Map<?, List<EventListener>> registry;
    private EventListener[] previous, guarded;
    private boolean disabled;

    boolean handlesAir() { return geometry != null; }

    static StageDelivery open() {
        if ((!ADAPTER && !PlatformStageGuard.enabled()) || NeoForge.EVENT_BUS.getClass() != EventBus.class) return null;
        try {
            if (!Subscribers.supported()) {
                LogUtils.getLogger().warn("Unrecognized event bus. Using normal event delivery");
                return null;
            }
            return new StageDelivery((EventBus)NeoForge.EVENT_BUS);
        } catch (Throwable error) {
            if (error instanceof VirtualMachineError fatal) throw fatal;
            LogUtils.getLogger().warn("Stage guard unavailable, using normal event delivery", error);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    StageDelivery(EventBus bus) throws Throwable {
        var lookup = MethodHandles.privateLookupIn(EventBus.class, MethodHandles.lookup());
        shutdown = lookup.findGetter(EventBus.class, "shutdown", boolean.class).bindTo(bus);
        check = lookup.findVirtual(EventBus.class, "doPostChecks", MethodType.methodType(void.class, Event.class)).bindTo(bus);
        dispatch = lookup.findVirtual(EventBus.class, "post",
                MethodType.methodType(Event.class, Event.class, EventListener[].class)).bindTo(bus);
        var listeners=lookup.findVirtual(EventBus.class,"getListenerList",MethodType.methodType(ListenerList.class,Class.class));
        list=(ListenerList)listeners.invoke(bus,RenderLevelStageEvent.class);
        geometry=ADAPTER ? (ListenerList)listeners.invoke(bus,AddSectionGeometryEvent.class) : null;
        layerPre=(ListenerList)listeners.invoke(bus,RenderGuiLayerEvent.Pre.class);
        layerPost=(ListenerList)listeners.invoke(bus,RenderGuiLayerEvent.Post.class);
        livingPre=(ListenerList)listeners.invoke(bus,RenderLivingEvent.Pre.class);
        livingPost=(ListenerList)listeners.invoke(bus,RenderLivingEvent.Post.class);
        nameTag=(ListenerList)listeners.invoke(bus,RenderNameTagEvent.class);
        registry = (Map<?, List<EventListener>>) lookup.findGetter(EventBus.class, "listeners", ConcurrentHashMap.class).invoke(bus);
    }

    private static final class Layers {
        static final StageDelivery delivery = open();
    }

    /** An empty snapshot cannot change the target. Always post exactly the snapshot
     * inspected, including when a mod registers a listener during an earlier layer. */
    public static boolean postEmptyLayer(RenderGuiLayerEvent event) {
        return Layers.delivery != null && Layers.delivery.finishLayer(event);
    }

    boolean finishLayer(RenderGuiLayerEvent event) {
        ListenerList listeners;
        if (event.getClass() == RenderGuiLayerEvent.Pre.class) listeners = layerPre;
        else if (event.getClass() == RenderGuiLayerEvent.Post.class) listeners = layerPost;
        else return false;
        var current = listeners.getListeners();
        if (current.length != 0) return false;
        post(event, current);
        return true;
    }

    /** Empty sections cannot generate vertices without an extension. Dispatch
     * exactly the array inspected here. A later registration belongs to the
     * next event, just as with an ordinary synchronous post. */
    boolean finishAir(ClientLevel level,int x,int y,int z) {
        if (disabled || geometry == null) return false;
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
            boolean[] linked = Subscribers.proof(live, registry, !ADAPTER);
            int hits = 0;
            for (boolean verified : linked) if (verified) hits++;
            guarded = guard(live, linked, ADAPTER);
            previous = live;
            if (ADAPTER) LogUtils.getLogger().info("HaikalatHost ASM covered {} of {} stage listeners", hits, live.length);
            else LogUtils.getLogger().info("HaikalatHost platform guarded {} of {} stage listeners",
                    guarded == null ? 0 : hits, live.length);
            return guarded;
        } catch (RuntimeException | LinkageError error) {
            disabled = true;
            LogUtils.getLogger().warn("Cannot prove subscriber coverage", error);
            return null;
        }
    }

    static EventListener[] guard(EventListener[] live, boolean[] linked, boolean adapter) {
        if (linked.length != live.length) return null;
        boolean any = false;
        for (boolean verified : linked) {
            if (!verified && !adapter) return null;
            any |= verified;
        }
        if (!any) return live.length == 0 && !adapter ? live : null;
        var result = live.clone();
        for (int i = 0; i < live.length; i++) result[i] = new OrderedListener(live[i], linked[i]);
        return result;
    }

    /** Cheap rejection before reading the unposed model. Recheck at dispatch. */
    public static boolean observesLiving() {
        var delivery=Layers.delivery;
        return delivery==null || delivery.disabled || delivery.livingPre.getListeners().length!=0
                || delivery.nameTag.getListeners().length!=0 || delivery.livingPost.getListeners().length!=0;
    }

    /** Pre was already posted. Finish an invisible body only if there is no observer of the
     * posed model and no layer or default name draw between these two exact snapshots. */
    public static boolean postEmptyLiving(RenderNameTagEvent name, RenderLivingEvent.Post<?,?> post) {
        var delivery=Layers.delivery;
        return delivery!=null && delivery.finishLiving(name,post);
    }

    boolean finishLiving(RenderNameTagEvent name, RenderLivingEvent.Post<?,?> completed) {
        if (disabled || livingPre.getListeners().length!=0) return false;
        var names=nameTag.getListeners();
        var after=livingPost.getListeners();
        if (names.length!=0 || after.length!=0) return false;
        post(name,names);
        post(completed,after);
        return true;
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

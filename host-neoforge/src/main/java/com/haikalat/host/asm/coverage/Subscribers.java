package com.haikalat.host.asm.coverage;

import com.haikalat.host.asm.bridge.Covered;
import com.haikalat.host.bootstrap.PlatformStageGuard;
import java.lang.reflect.Method;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import net.neoforged.bus.EventBus;
import net.neoforged.bus.ListenerList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.neoforged.bus.SubscribeEventListener;
import net.neoforged.bus.api.EventListener;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/** Compare actual listener identity, never a generated name or the event name. */
public final class Subscribers {
    private static final String BUS_805="b968175b2b5b79d3755467e687530effdf6714cfa3428246b1162571bbc3dd0b";

    /** The published module descriptor has no version. Match the audited classes themselves. */
    public static boolean supported() {
        try {
            var digest=MessageDigest.getInstance("SHA-256");
            for (var type : List.of(EventBus.class,ListenerList.class,SubscribeEventListener.class)) {
                try (var input=type.getResourceAsStream(type.getSimpleName()+".class")) {
                    if (input==null) return false;
                    digest.update(input.readAllBytes());
                }
            }
            return BUS_805.equals(HexFormat.of().formatHex(digest.digest()));
        } catch (IOException | NoSuchAlgorithmException failure) {
            return false;
        }
    }

    public static boolean[] proof(EventListener[] ordered, Map<?, List<EventListener>> registered, boolean platformOnly) {
        var linked = Collections.newSetFromMap(new IdentityHashMap<EventListener, Boolean>());
        registered.forEach((key, handlers) -> {
            Class<?> owner = key instanceof Class<?> type ? type
                    : key instanceof Method method ? method.getDeclaringClass() : null;
            if (owner == null || owner.getClassLoader() != Covered.class.getClassLoader()
                    || platformOnly && !PlatformStageGuard.monitor(owner.getName())
                    || !transformed(owner)) return;
            synchronized (handlers) {
                for (var handler : handlers) {
                    if (handler instanceof SubscribeEventListener annotation) {
                        linked.add(handler);
                        linked.add(annotation.getWithoutCheck());
                    }
                }
            }
        });
        boolean[] result = new boolean[ordered.length];
        for (int i = 0; i < result.length; i++) result[i] = linked.contains(ordered[i]);
        return result;
    }

    /** A class carrying the annotation in its original jar did not prove a rewrite at load time. */
    static boolean transformed(Class<?> owner) {
        if (owner.getDeclaredAnnotation(Covered.class) == null) return false;
        String name = owner.getName().replace('.', '/');
        try (var input = owner.getResourceAsStream("/" + name + ".class")) {
            if (input == null) return false;
            var original = new ClassNode();
            new ClassReader(input).accept(original, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
            String marker = org.objectweb.asm.Type.getDescriptor(Covered.class);
            return name.equals(original.name) && (original.visibleAnnotations == null
                    || original.visibleAnnotations.stream().noneMatch(a -> marker.equals(a.desc)));
        } catch (IOException | RuntimeException failure) {
            return false;
        }
    }

    private Subscribers() {}
}

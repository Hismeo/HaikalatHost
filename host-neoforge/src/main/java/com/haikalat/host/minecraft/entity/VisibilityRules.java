package com.haikalat.host.minecraft.entity;

import com.haikalat.host.renderer.api.input.EntityBatch.Range;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.ThrowableProjectile;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Resolve public overrides once per concrete class. No reflective invocation, field
 * access or instance retention. Any unrecognized owner keeps its visibility predicate. */
enum VisibilityRules {
    STANDARD, CUSTOM_CULL, EXTERNAL;

    private static final MethodHandles.Lookup LOOKUP = MethodHandles.publicLookup();
    private static final MethodType POSITION = MethodType.methodType(boolean.class, double.class, double.class, double.class);
    private static final MethodType CULL = POSITION.insertParameterTypes(0, Entity.class, Frustum.class);
    private static final MethodType DISTANCE = MethodType.methodType(boolean.class, double.class);

    // Class.getMethod can resolve every declared method's parameter types on
    // first access, triggering unrelated class loads on the render thread.
    // Resolve just the virtual slot, including compiler-generated bridges.
    static Class<?> owner(Class<?> type, String name, MethodType signature) throws ReflectiveOperationException {
        try {
            var method = LOOKUP.findVirtual(type, name, signature);
            return LOOKUP.revealDirect(method).getDeclaringClass();
        } catch (IllegalAccessException | IllegalArgumentException inaccessible) {
            // Non-public subclasses and qualified module exports can still
            // expose public overrides to reflection.
            return type.getMethod(name, signature.parameterArray()).getDeclaringClass();
        }
    }

    private static final ClassValue<VisibilityRules> RENDERERS = new ClassValue<>() {
        @Override protected VisibilityRules computeValue(Class<?> type) {
            if (!type.getName().startsWith("net.minecraft.client.renderer.entity.")) return EXTERNAL;
            try {
                return owner(type, "shouldRender", CULL) == EntityRenderer.class ? STANDARD : CUSTOM_CULL;
            } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
                return CUSTOM_CULL;
            }
        }
    };

    private static final ClassValue<Range> DISTANCES = new ClassValue<>() {
        @Override protected Range computeValue(Class<?> type) {
            if (!type.getName().startsWith("net.minecraft.")) return Range.EXTERNAL;
            try {
                if (owner(type, "shouldRender", POSITION) != Entity.class) return Range.EXTERNAL;
                var owner = owner(type, "shouldRenderAtSqrDistance", DISTANCE);
                if (owner==Entity.class) return Range.DEFAULT;
                if (owner==ArmorStand.class) return Range.STAND;
                if (owner==ThrowableProjectile.class) return Range.THROWN;
                if (owner==AbstractArrow.class || owner==RemotePlayer.class) return Range.EXTENDED;
            } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
                return Range.EXTERNAL;
            }
            return Range.EXTERNAL;
        }
    };

    static VisibilityRules renderer(EntityRenderer<?> renderer) { return RENDERERS.get(renderer.getClass()); }
    static Range distance(Entity entity) { return DISTANCES.get(entity.getClass()); }
}

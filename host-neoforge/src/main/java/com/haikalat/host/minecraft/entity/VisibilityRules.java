package com.haikalat.host.minecraft.entity;

import com.haikalat.host.renderer.api.input.EntityBatch.Range;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.ThrowableProjectile;

/** Resolve public overrides once per concrete class. No reflective invocation, field
 * access or instance retention. Any unrecognized owner keeps its visibility predicate. */
enum VisibilityRules {
    STANDARD, CUSTOM_CULL, EXTERNAL;

    private static final ClassValue<VisibilityRules> RENDERERS = new ClassValue<>() {
        @Override protected VisibilityRules computeValue(Class<?> type) {
            if (!type.getName().startsWith("net.minecraft.client.renderer.entity.")) return EXTERNAL;
            try {
                var method = type.getMethod("shouldRender", Entity.class, Frustum.class,
                        double.class, double.class, double.class);
                return method.getDeclaringClass() == EntityRenderer.class ? STANDARD : CUSTOM_CULL;
            } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
                return CUSTOM_CULL;
            }
        }
    };

    private static final ClassValue<Range> DISTANCES = new ClassValue<>() {
        @Override protected Range computeValue(Class<?> type) {
            if (!type.getName().startsWith("net.minecraft.")) return Range.EXTERNAL;
            try {
                if (type.getMethod("shouldRender",double.class,double.class,double.class).getDeclaringClass()
                        != Entity.class) return Range.EXTERNAL;
                var owner=type.getMethod("shouldRenderAtSqrDistance",double.class).getDeclaringClass();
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

package com.haikalat.host.minecraft.entity;

import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.GuardianRenderer;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.entity.PigRenderer;
import net.minecraft.client.model.PigModel;
import net.minecraft.client.model.CowModel;
import net.minecraft.client.model.SheepModel;
import net.minecraft.client.renderer.entity.SheepRenderer;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.Sheep;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.ThrowableProjectile;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodType;

import static org.junit.jupiter.api.Assertions.*;

public class VisibilityRulesTest {
    @Test void skippedPosesRequireAnExactEntityRendererAndRig() {
        assertTrue(EntityInput.boundedRig(Rig.QUADRUPED,Pig.class,PigRenderer.class,PigModel.class));
        assertTrue(EntityInput.boundedRig(Rig.SHEEP,Sheep.class,SheepRenderer.class,SheepModel.class));
        assertFalse(EntityInput.boundedRig(Rig.SHEEP,Pig.class,SheepRenderer.class,SheepModel.class));
        assertFalse(EntityInput.boundedRig(Rig.QUADRUPED,Pig.class,SheepRenderer.class,PigModel.class));
        assertFalse(EntityInput.boundedRig(Rig.QUADRUPED,Pig.class,PigRenderer.class,CowModel.class));
        assertFalse(EntityInput.boundedRig(Rig.CUSTOM,Pig.class,PigRenderer.class,PigModel.class));
        assertFalse(EntityInput.boundedRig(Rig.SHEEP,Sheep.class,Custom.class,SheepModel.class));
    }

    public static class Base<T> {
        public boolean check(T input) { throw new AssertionError("visibility method invoked"); }
    }
    public static class Custom extends Base<String> {
        @Override public boolean check(String input) { throw new AssertionError("child method invoked"); }
    }
    static final class Local extends Base<Object> {
        @Override public boolean check(Object input) { throw new AssertionError("local method invoked"); }
    }
    public static class Child extends Custom {}

    public static class OptionalModel {}
    public static class Renderer {
        public boolean check(Object input) { return true; }
        public OptionalModel unused() { return null; }
    }

    @Test void visibilityDoesNotResolveUnrelatedMethodSignatures() throws Exception {
        // This loader only sees JDK types and the renderer, never OptionalModel.
        var loader = new ClassLoader(null) {
            Class<?> renderer() throws java.io.IOException {
                try (var in = Renderer.class.getResourceAsStream("VisibilityRulesTest$Renderer.class")) {
                    assertNotNull(in);
                    byte[] bytes = in.readAllBytes();
                    return defineClass(Renderer.class.getName(), bytes, 0, bytes.length);
                }
            }
        };
        var renderer = loader.renderer();
        assertSame(renderer, VisibilityRules.owner(renderer, "check", MethodType.methodType(boolean.class, Object.class)));
        assertThrows(ClassNotFoundException.class, () -> loader.loadClass(OptionalModel.class.getName()));
    }

    @Test void inheritedBridgesAndNonPublicOverridesKeepTheirOwner() throws ReflectiveOperationException {
        var check = MethodType.methodType(boolean.class, Object.class);
        assertSame(Base.class, VisibilityRules.owner(Base.class, "check", check));
        assertSame(Custom.class, VisibilityRules.owner(Custom.class, "check", check));
        assertSame(Custom.class, VisibilityRules.owner(Child.class, "check", check));
        assertSame(Local.class, VisibilityRules.owner(Local.class, "check", check));
        assertThrows(NoSuchMethodException.class, () -> VisibilityRules.owner(Child.class, "unknown", check));
    }

    @Test void gameVisibilityMethodsMatchTheOriginalResolution() throws ReflectiveOperationException {
        var position = MethodType.methodType(boolean.class, double.class, double.class, double.class);
        var distance = MethodType.methodType(boolean.class, double.class);
        for (var type : new Class<?>[]{Entity.class, Guardian.class, ArmorStand.class,
                AbstractArrow.class, ThrowableProjectile.class, RemotePlayer.class}) {
            same(type, "shouldRender", position);
            same(type, "shouldRenderAtSqrDistance", distance);
        }
        var cull = position.insertParameterTypes(0, Entity.class, Frustum.class);
        for (var type : new Class<?>[]{EntityRenderer.class, GuardianRenderer.class, ItemEntityRenderer.class}) {
            same(type, "shouldRender", cull);
        }
    }

    private static void same(Class<?> type, String name, MethodType signature) throws ReflectiveOperationException {
        assertSame(type.getMethod(name, signature.parameterArray()).getDeclaringClass(),
                VisibilityRules.owner(type, name, signature), type.getName());
    }
}

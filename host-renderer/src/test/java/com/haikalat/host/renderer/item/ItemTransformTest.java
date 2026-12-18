package com.haikalat.host.renderer.item;

import com.haikalat.host.renderer.api.asset.ItemMesh;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ItemTransformTest {
    @Test void appliesEachHandTransformOnTopOfTheLivePoseInDisplayOrder() {
        Matrix4f hand = new Matrix4f().translation(1.81f, -4.3f, 3.12f).rotateZYX(.13f, -.81f, 1.7f);
        Matrix4f original = new Matrix4f(hand);
        Quaternionf scratch = new Quaternionf();
        Matrix4f dst = new Matrix4f();
        ItemMesh item = new ItemMesh();
        for (int sign : new int[]{1, -1}) {
            item.reset();
            item.standardTransform = true;
            item.translation.set(sign * .125f, .25f, -.75f);
            item.rotation.set(5, 135 * sign, 67.5f * sign);
            item.scale.set(.25f, 1.5f, -.75f);
            item.rightRotation.set(-30, sign * 20, sign * 35);
            float deg = (float) (Math.PI / 180);
            Matrix4f expected = new Matrix4f(hand).translate(sign * .125f, .25f, -.75f)
                    .rotate(new Quaternionf().rotationXYZ(5 * deg, 135 * sign * deg, 67.5f * sign * deg))
                    .scale(.25f, 1.5f, -.75f)
                    .rotate(new Quaternionf().rotationXYZ(-30 * deg, sign * 20 * deg, sign * 35 * deg))
                    .translate(-.5f, -.5f, -.5f);
            assertSame(dst, Items.position(item, hand, dst, scratch));
            assertEquals(expected, dst);
            // Precomposing the same transforms can round hand-space depth differently.
            Matrix4f local = Items.position(item, new Matrix4f(), new Matrix4f(), scratch);
            assertNotEquals(expected, new Matrix4f(hand).mul(local));
            assertEquals(original, hand);
        }
    }

    @Test void customMatrixAndMissingTransformDoNotInheritAnotherStack() {
        ItemMesh item = new ItemMesh();
        item.standardTransform = true;
        item.rotation.set(45, 180, 30);
        item.reset();
        assertFalse(item.standardTransform);
        item.transform.translation(.25f, .5f, -.125f).rotateY(1.37f).scale(2, 3, 1);
        Matrix4f base = new Matrix4f().rotateX(.389f);
        Matrix4f expected = new Matrix4f(base).mul(item.transform).translate(-.5f, -.5f, -.5f);
        Matrix4f dst = new Matrix4f();
        Quaternionf scratch = new Quaternionf();
        assertEquals(expected, Items.position(item, base, dst, scratch));
        item.reset();
        assertEquals(new Matrix4f(base).translate(-.5f, -.5f, -.5f), Items.position(item, base, dst, scratch));
    }
}

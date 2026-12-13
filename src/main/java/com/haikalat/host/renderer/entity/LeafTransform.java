package com.haikalat.host.renderer.entity;

import com.google.common.collect.ImmutableList;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.geom.ModelPart;

import java.util.List;

/** A one-shot destination for a private ModelPart leaf. Not a pool of public PoseStack entries. */
public interface LeafTransform {
    void haikalatHost$offer(PoseStack.Pose destination);

    /** Vanilla PartDefinition.bake produces immutable cubes. Subclasses may keep the Pose reference. */
    static boolean stockCubes(List<ModelPart.Cube> cubes) {
        if (!(cubes instanceof ImmutableList<?>) || cubes.isEmpty()) return false;
        for (int i = 0; i < cubes.size(); i++) if (cubes.get(i).getClass() != ModelPart.Cube.class) return false;
        return true;
    }
}

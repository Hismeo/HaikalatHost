package com.haikalat.host.minecraft.access;

import net.minecraft.client.model.geom.ModelPart;

public interface AgeableParts {
    Iterable<ModelPart> host$head();
    Iterable<ModelPart> host$body();
    float host$headScale();
    float host$headY();
    float host$headZ();
    float host$bodyScale();
    float host$bodyY();
    boolean host$scaleHead();
}

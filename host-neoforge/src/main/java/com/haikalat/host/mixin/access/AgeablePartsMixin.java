package com.haikalat.host.mixin.access;

import com.haikalat.host.minecraft.access.AgeableParts;
import net.minecraft.client.model.AgeableListModel;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(AgeableListModel.class)
public interface AgeablePartsMixin extends AgeableParts {
    @Override @Invoker("headParts") Iterable<ModelPart> host$head();
    @Override @Invoker("bodyParts") Iterable<ModelPart> host$body();
    @Override @Accessor("babyHeadScale") float host$headScale();
    @Override @Accessor("babyYHeadOffset") float host$headY();
    @Override @Accessor("babyZHeadOffset") float host$headZ();
    @Override @Accessor("babyBodyScale") float host$bodyScale();
    @Override @Accessor("bodyYOffset") float host$bodyY();
    @Override @Accessor("scaleHead") boolean host$scaleHead();
}

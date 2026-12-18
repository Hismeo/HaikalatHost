package com.haikalat.host.renderer.graph.target;

import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Targets;
import com.kaleblangley.haikalat.core.presentation.PresentationTarget;

public final class TargetSet {
    private final Target[] tokens = new Target[Target.Slot.values().length];
    private final PresentationTarget[] leases = new PresentationTarget[tokens.length];

    public PresentationTarget borrow(Targets source, Target.Slot slot) {
        return borrow(source.require(slot), slot);
    }

    public PresentationTarget current(Target.Slot slot) { return leases[slot.ordinal()]; }

    public PresentationTarget borrow(Target target, Target.Slot slot) {
        int index = slot.ordinal();
        if (!target.equals(tokens[index])) {
            tokens[index] = target;
            leases[index] = PresentationTarget.borrowed(target.framebuffer(), null, null,
                    target.width(), target.height(), target.generation());
        }
        return leases[index];
    }
}

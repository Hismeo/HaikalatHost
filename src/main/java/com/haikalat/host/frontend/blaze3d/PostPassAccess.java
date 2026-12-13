package com.haikalat.host.frontend.blaze3d;

import com.mojang.blaze3d.pipeline.RenderTarget;

import java.util.List;
import java.util.function.IntSupplier;

/** Contacts provenanced to PostChain's parser, never inferred from an arbitrary supplier. */
public interface PostPassAccess {
    void haikalatHost$identify(List<String> auxiliarySamplers);
    void haikalatHost$bindAuxiliary(String sampler, IntSupplier supplier, RenderTarget target, boolean depth);
}

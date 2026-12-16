package com.haikalat.host.pipeline.post;

import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.resource.BorrowedTarget;
import com.haikalat.host.resource.ProgramGeneration;
import com.kaleblangley.haikalat.backend.GlCapabilityContract;
import com.kaleblangley.haikalat.backend.RenderFormat;
import com.kaleblangley.haikalat.core.device.GlRenderDevice;
import com.kaleblangley.haikalat.core.graph.RenderGraph;
import com.kaleblangley.haikalat.core.presentation.ExternalAttachment;
import com.kaleblangley.haikalat.core.presentation.PresentationTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.EffectInstance;
import net.minecraft.client.renderer.PostPass;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

import static org.lwjgl.opengl.GL45C.*;

/** A local graph for one real PostPass draw with Minecraft's already prepared bindings. */
public final class PostPassRuntime implements AutoCloseable {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String OUTPUT = "output";

    private record Auxiliary(String sampler, IntSupplier supplier, RenderTarget target, boolean depth) {}
    private record Read(String sampler, BorrowedTarget target, boolean depth) {
        int texture() { return depth ? target.depth() : target.color(); }
    }
    private record Attachments(BorrowedTarget output, List<Read> inputs) {
        boolean current() {
            if (!output.isCurrent()) return false;
            for (Read read : inputs) if (!read.target.isCurrent()) return false;
            return true;
        }
    }
    private record Plan(Attachments attachments, RenderGraph graph, PresentationTarget presentation) {}

    private final String name;
    private final RenderTarget input;
    private final RenderTarget output;
    private final List<String> expectedSamplers;
    private final List<Auxiliary> auxiliary;
    private final GlRenderDevice device = new GlRenderDevice();
    private final GlCapabilityContract.ContextIdentity dispatch = GlCapabilityContract.captureCurrentDispatch();
    private final EffectInstance effect;
    private final int linkedProgram;
    private Plan active;
    private Attachments rejected;
    private boolean disabled;
    private int indexType;
    private long draws;

    public PostPassRuntime(PostPass pass, List<String> expectedSamplers) {
        name = pass.getName();
        effect = pass.getEffect();
        linkedProgram = effect.getId();
        input = pass.inTarget;
        output = pass.outTarget;
        this.expectedSamplers = expectedSamplers;
        auxiliary = new ArrayList<>(expectedSamplers.size());
    }

    public void addAuxiliary(String sampler, IntSupplier supplier, RenderTarget target, boolean depth) {
        auxiliary.add(new Auxiliary(sampler, supplier, target, depth));
    }

    public boolean prepare(List<String> names, List<IntSupplier> suppliers, EffectInstance current) {
        if (disabled || current != effect || !ProgramGeneration.originalLink(current) || current.getId() != linkedProgram
                || !names.equals(expectedSamplers) || suppliers.size() != expectedSamplers.size()
                || auxiliary.size() != expectedSamplers.size()
                || !dispatch.matchesCurrentDispatch()) return false;
        for (int i = 0; i < auxiliary.size(); i++) {
            Auxiliary entry = auxiliary.get(i);
            if (entry.supplier != suppliers.get(i) || !entry.sampler.equals(names.get(i))
                    || entry.depth != entry.sampler.endsWith("DepthSampler")) return false;
        }
        if (glGetInteger(GL_CURRENT_PROGRAM) != linkedProgram || glIsEnabled(GL_SCISSOR_TEST)) return false;
        if (active == null || !active.attachments.current()) {
            if (rejected != null && rejected.current()) return false;
            // The previous inputs have expired. Publish all graph-local objects together
            // only after validation, compilation and sealing of the replacement.
            Plan previous = active;
            active = build();
            if (previous != null) previous.graph.close();
            if (active == null) return false;
        }
        return glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == active.attachments.output.framebuffer();
    }

    private Plan build() {
        rejected = null;
        var nextDestination = BorrowedTarget.tryCapture(output);
        var diffuse = BorrowedTarget.tryCapture(input);
        if (nextDestination == null || !nextDestination.isCurrent() || diffuse == null || !diffuse.isCurrent()) return null;
        var nextReads = new ArrayList<Read>(1 + auxiliary.size());
        nextReads.add(new Read("DiffuseSampler", diffuse, false));
        for (Auxiliary aux : auxiliary) {
            var target = BorrowedTarget.tryCapture(aux.target);
            if (target == null || !target.isCurrent()) return null;
            nextReads.add(new Read(aux.sampler, target, aux.depth));
        }

        var attachments = new Attachments(nextDestination, List.copyOf(nextReads));
        RenderGraph candidate = null;
        boolean published = false;
        try {
            verifySamplerBindings(nextReads);
            validateTarget(nextDestination);
            ExternalAttachment color = describe(nextDestination, false);
            ExternalAttachment depth = output.useDepth ? describe(nextDestination, true) : null;
            var nextPresentation = PresentationTarget.borrowed(nextDestination.framebuffer(), color, depth,
                    nextDestination.width(), nextDestination.height(), nextDestination.generation());
            candidate = new RenderGraph(nextDestination.width(), nextDestination.height());
            candidate.importPresentationTarget(OUTPUT, nextPresentation);
            // PostPass already established FBO, state and dynamic uniforms through Blaze3D.
            var pass = candidate.addPass("minecraft.post." + name).writeToExternalTarget().noClear()
                    .borrowsExternalStorage(OUTPUT);
            for (Read read : nextReads) {
                int texture = read.texture();
                if (texture <= 0 || texture == nextDestination.color() || texture == nextDestination.depth()) {
                    throw new IllegalArgumentException("missing or aliased sampler " + read.sampler);
                }
                validateTarget(read.target);
                ExternalAttachment attachment = describe(read.target, read.depth);
                if (read.depth) {
                    // Managed depth reads require a Core-owned producer. Here raster writes
                    // from the original chain precede this independent GL draw.
                    candidate.importExternalDepth(read.sampler, attachment);
                    pass.samplesStorageImage(read.sampler);
                } else {
                    candidate.importExternalColor(read.sampler, attachment);
                    pass.readsColorAttachment(read.sampler);
                }
            }
            pass.execute((resources, commands) -> commands.drawElements(GL_TRIANGLES, 6, indexType));
            candidate.compile();
            candidate.sealTopology();
            if (!attachments.current() || !ProgramGeneration.originalLink(effect)) return null;
            if (HostOptions.DIAGNOSTICS) LOG.info("Haikalat post graph {} reads={} output={} generation={}",
                    name, nextReads.stream().map(Read::sampler).toList(), nextDestination.framebuffer(), nextDestination.generation());
            var plan = new Plan(attachments, candidate, nextPresentation);
            published = true;
            return plan;
        } catch (RuntimeException unavailable) {
            // Cache a rejection for this exact generation, not for all future resizes.
            rejected = attachments;
            if (HostOptions.DIAGNOSTICS) LOG.info("Haikalat post external {}: {}", name, unavailable.getMessage());
            return null;
        } finally {
            if (!published && candidate != null) candidate.close();
        }
    }

    /** Validate the actual units set by EffectInstance.apply once per attachment generation.
     * The stock pass reassigns these same suppliers before each draw; do not call them twice. */
    private void verifySamplerBindings(List<Read> inputs) {
        int previous = glGetInteger(GL_ACTIVE_TEXTURE);
        try {
            for (Read read : inputs) {
                int location = glGetUniformLocation(linkedProgram, read.sampler);
                int unit = location == -1 ? -1 : glGetUniformi(linkedProgram, location);
                if (unit < 0 || unit >= inputs.size()) {
                    throw new IllegalArgumentException("unexpected sampler unit " + read.sampler);
                }
                glActiveTexture(GL_TEXTURE0 + unit);
                if (glGetInteger(GL_TEXTURE_BINDING_2D) != read.texture()) {
                    throw new IllegalArgumentException("unexpected sampled texture " + read.sampler);
                }
            }
        } finally {
            glActiveTexture(previous);
        }
    }

    /** The immediate quad has already been uploaded by Blaze3D. A failed submission cannot be replayed. */
    public void draw(int indexType) {
        var plan = active;
        if (disabled || plan == null || !plan.attachments.current() || !ProgramGeneration.originalLink(effect)
                || !dispatch.matchesCurrentDispatch()) {
            throw new IllegalStateException("PostPass changed during quad upload: " + name);
        }
        this.indexType = indexType;
        device.invalidateState();
        try {
            plan.graph.execute(device, plan.presentation);
            draws++;
        } catch (RuntimeException | Error failure) {
            disabled = true;
            throw failure;
        } finally {
            device.invalidateState();
        }
    }

    private static void validateTarget(BorrowedTarget target) {
        if (target.framebuffer() <= 0 || target.color() <= 0
                || glGetNamedFramebufferAttachmentParameteri(target.framebuffer(), GL_COLOR_ATTACHMENT0,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) != target.color()
                || (target.identity().useDepth && (target.depth() <= 0
                        || glGetNamedFramebufferAttachmentParameteri(target.framebuffer(), GL_DEPTH_ATTACHMENT,
                                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) != target.depth()))) {
            throw new IllegalArgumentException("framebuffer attachments changed");
        }
    }

    private static ExternalAttachment describe(BorrowedTarget target, boolean depth) {
        int texture = depth ? target.depth() : target.color();
        int width = target.width(), height = target.height();
        if (texture <= 0 || glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_WIDTH) != width
                || glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_HEIGHT) != height) {
            throw new IllegalArgumentException("unexpected texture extent");
        }
        int format = glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_INTERNAL_FORMAT);
        if (!depth && format == GL_RGBA8) return ExternalAttachment.borrowedColor(texture, RenderFormat.RGBA8, width, height);
        if (depth && format == GL_DEPTH24_STENCIL8) return ExternalAttachment.borrowedDepthStencil(texture, width, height);
        if (depth && (format == GL_DEPTH_COMPONENT24 || (format == GL_DEPTH_COMPONENT
                && glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_DEPTH_SIZE) == 24))) {
            return ExternalAttachment.borrowedDepth(texture, RenderFormat.DEPTH_COMPONENT24, width, height);
        }
        throw new IllegalArgumentException("unsupported borrowed texture format 0x" + Integer.toHexString(format));
    }

    @Override public void close() {
        disabled = true;
        var previous = active;
        active = null;
        rejected = null;
        auxiliary.clear();
        if (previous != null) previous.graph.close();
        if (HostOptions.DIAGNOSTICS) LOG.info("Haikalat post totals: program={} translated_draws={}", name, draws);
    }
}

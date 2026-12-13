package com.haikalat.host.pipeline.post;

import com.haikalat.host.frontend.blaze3d.LinkedShaderStages;
import com.kaleblangley.haikalat.backend.GlCapabilityContract;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.EffectInstance;
import net.minecraft.server.packs.resources.ResourceProvider;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Minecraft 1.21.1 program files. Their GLSL has no includes or image side effects. */
public final class KnownPostPrograms {
    private record Program(String vertex, String fragment, List<String> samplers) {
        Program(String vertex, String fragment) { this(vertex, fragment, List.of()); }
    }

    private static final Map<String, Program> PROGRAMS = Map.of(
            "blit", new Program("blit", "blit"),
            "box_blur", new Program("blur", "box_blur"),
            "entity_outline", new Program("sobel", "entity_sobel"),
            "entity_outline_box_blur", new Program("blur", "entity_outline_box_blur"),
            "transparency", new Program("screenquad", "transparency", List.of("DiffuseDepthSampler",
                    "TranslucentSampler", "TranslucentDepthSampler", "ItemEntitySampler", "ItemEntityDepthSampler",
                    "ParticlesSampler", "ParticlesDepthSampler", "CloudsSampler", "CloudsDepthSampler",
                    "WeatherSampler", "WeatherDepthSampler")));
    private static final GlslPreprocessor EFFECT_PREPROCESSOR = new GlslPreprocessor() {
        @Override public String applyImport(boolean relative, String name) {
            throw new IllegalArgumentException("Unexpected import in known effect " + name);
        }
    };
    private static final Map<String, String> HASHES = Map.ofEntries(
            Map.entry("blit.fsh", "3bdcbb97263fbd34889e3f8f6cdb6090d08f35b82e665d827d379c6edb666f15"),
            Map.entry("blit.json", "d1a943e9db1643e8f52af3768656a47f4e96ff5967907728b8e7780ac5e43e30"),
            Map.entry("blit.vsh", "a9d2dda60f4b2708e9f57162ae4653963bb4fafa7b3a32718635f0e0e49fbac6"),
            Map.entry("blur.vsh", "5ea9db3d30408c61ef4c7f8d304c31522f9cc61aa8ac741bbff659ad940a27a8"),
            Map.entry("box_blur.fsh", "bd90fa7c48f667f10333215ca745674fcd6f8584a430f4677e7c2d889bd96e34"),
            Map.entry("box_blur.json", "803153d66ac5c633e27a202a7cdd85dfca9a63ffd796af8f4c34cd63e71c24c2"),
            Map.entry("entity_outline.json", "6ceff6399a12249c0adb8701a3916208875e168ee561fcfe2fa0d4c863ca6c4a"),
            Map.entry("entity_outline_box_blur.fsh", "0ca0d091c150a5991a5c59f5c5f41ad4f1e7108fe2bd266cdc01d107ea45790d"),
            Map.entry("entity_outline_box_blur.json", "622b42c9411630d938d1efd8dd883613d036580dfff5e2bd877cf4849da9fa22"),
            Map.entry("entity_sobel.fsh", "ca24ddd458a35458c0397d5acecf5be4794b415e67a84c6c713446a7bd62d3aa"),
            Map.entry("screenquad.vsh", "916a2a1a5c2e91ca6419a109d63af8211cfb6120aa88674d9c2f04cadac82697"),
            Map.entry("sobel.vsh", "cbb0d76e3d08f362be92d128dd341e2eab6f9026417d696e99fcdd3d107e09f9"),
            Map.entry("transparency.fsh", "e8547fb20e826eb6cf1c6e6eacf56c5ef2367f71a88c5827cbb16881b1042b50"),
            Map.entry("transparency.json", "e89e7d1e3c32a317e2b0be0c824afb85e448edde6d5e200fd1b94d23343b61c2"));

    private KnownPostPrograms() {}

    /** Returns the auxiliary sampler contract, or null for an unknown linked program. */
    public static List<String> auxiliarySamplers(ResourceProvider resources, EffectInstance effect) {
        String name = effect.getName();
        Program program = PROGRAMS.get(name);
        if (!RenderSystem.isOnRenderThread() || program == null || effect.getClass() != EffectInstance.class
                || !GlCapabilityContract.inspectCurrent().meetsRequirements()
                || !program.vertex().equals(effect.getVertexProgram().getName())
                || !program.fragment().equals(effect.getFragmentProgram().getName())) return null;
        if (knownFile(resources, name + ".json") == null) return null;
        String vertex = knownFile(resources, program.vertex() + ".vsh");
        String fragment = knownFile(resources, program.fragment() + ".fsh");
        if (vertex == null || fragment == null) return null;
        try {
            if (LinkedShaderStages.matches(effect.getId(), String.join("", EFFECT_PREPROCESSOR.process(vertex)),
                    String.join("", EFFECT_PREPROCESSOR.process(fragment)))) {
                return program.samplers();
            }
        } catch (RuntimeException unavailable) {
            return null;
        }
        return null;
    }

    private static String knownFile(ResourceProvider resources, String file) {
        try {
            return LinkedShaderStages.verifiedSource(resources, "shaders/program/" + file, HASHES.get(file));
        } catch (IOException | RuntimeException unavailable) {
            return null;
        }
    }
}

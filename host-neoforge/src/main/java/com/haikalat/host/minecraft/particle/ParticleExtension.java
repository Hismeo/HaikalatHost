package com.haikalat.host.minecraft.particle;

import com.haikalat.host.diagnostics.DrawCoverage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.Tesselator;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;

/** One contiguous run of unsupported native particles. Never retained by a CPU page. */
final class ParticleExtension {
    private ParticleExtension() {}

    static void draw(Minecraft game, Camera camera, LightTexture light, float tick, DrawCoverage.Category coverage,
                     ParticleRenderType type, Iterable<Particle> particles) {
        light.turnOnLightLayer();
        try {
            RenderSystem.enableDepthTest();
            RenderSystem.setShader(GameRenderer::getParticleShader);
            var buffer = type.begin(Tesselator.getInstance(), game.getTextureManager());
            if (buffer == null) return;
            for (var particle : particles) {
                coverage.route(particle.getClass(), false);
                particle.render(buffer, camera, tick);
            }
            var mesh = buffer.build();
            if (mesh != null) BufferUploader.drawWithShader(mesh);
        } finally {
            RenderSystem.depthMask(true);
            RenderSystem.disableBlend();
            light.turnOffLightLayer();
        }
    }
}

package com.haikalat.host.bootstrap;

import org.objectweb.asm.tree.ClassNode;

import java.util.Set;

import static com.haikalat.host.bootstrap.MethodFingerprint.fingerprint;

/** Mekanism 10.7.20. Inspect live post-transform classes, never a copy from the source jar.
 * The extra draw logic is exactly age > 0 followed by the inherited billboard renderer. */
//TODO CAONIMADECHOUSHABI
public final class JetpackGuard {
    private static final String FLAME = "mekanism.client.particle.JetpackFlameParticle";
    private static final String SMOKE = "mekanism.client.particle.JetpackSmokeParticle";
    private static final String RADIATION = "mekanism.client.particle.RadiationParticle";
    private static final int FIRE = 1, ASH = 2, FIRE_SIZE = 4, ASH_SIZE = 8, RISING = 16, SMOKE_BASE = 32, RAD = 64;
    private static volatile int verified;

    private JetpackGuard() {}

    public static boolean accepts(String type) {
        int required = switch (type) {
            case FLAME -> FIRE | FIRE_SIZE | RISING;
            case SMOKE -> ASH | ASH_SIZE | SMOKE_BASE;
            case RADIATION -> RAD | ASH_SIZE | SMOKE_BASE;
            default -> 0;
        };
        return required != 0 && (verified & required) == required && ParticleGuard.stock();
    }

    static synchronized void inspect(ClassNode node, Set<String> other) {
        verified |= proof(node, other);
    }

    static int proof(ClassNode node, Set<String> other) {
        String name = node.name.replace('/', '.');
        if (other.contains(node.name) || other.contains(name)) return 0;
        return switch (name) {
            case FLAME -> jetpack(node, "FlameParticle",
                    "5609c0b1fcc70c91dde283d2c5cb261c0dc26fe2f67654f516c6693ee263d821",
                    "3e3747de24c521c73deac6215fe39c1462878f827589245e62fc3d900414bf8d") ? FIRE : 0;
            case SMOKE -> jetpack(node, "SmokeParticle",
                    "1e613ecf9d58ad81fb7c30ec186c3502a7051c06c009b003117a99f1695f7266",
                    "2aa329fe2f2d160c1edccf1aecacd8536e8326eb5209f150665dfa9cfa640128") ? ASH : 0;
            // Same age gate and inherited size as smoke, different gamma-sensitive light callback.
            case RADIATION -> jetpack(node, "SmokeParticle",
                    "fc8eda91cb5e90a1476505538f36fb31f9ef2b2e97fa698886e762e188603060",
                    "d8414018fa17465cad9ea064970be1ffb86a7e0d7691bc334469c1e225277315") ? RAD : 0;
            case "net.minecraft.client.particle.FlameParticle" ->
                    inherits(node, "RisingParticle", "getRenderType", "move", "getQuadSize", "getLightColor")
                    && "08e9a9b2ba405615f6bd5e9c617636dfc6f4cdf4a415652b9a74bee906e2518e"
                    .equals(fingerprint(node, "getQuadSize")) ? FIRE_SIZE : 0;
            case "net.minecraft.client.particle.BaseAshSmokeParticle" ->
                    inherits(node, "TextureSheetParticle", "getRenderType", "getQuadSize", "tick")
                    && "c4f0f573a73669e0eb65fbf751cb39e809073ddca23b252d048b5d2923609ee8"
                    .equals(fingerprint(node, "getQuadSize")) ? ASH_SIZE : 0;
            case "net.minecraft.client.particle.RisingParticle" -> inherits(node, "TextureSheetParticle") ? RISING : 0;
            case "net.minecraft.client.particle.SmokeParticle" -> inherits(node, "BaseAshSmokeParticle") ? SMOKE_BASE : 0;
            default -> 0;
        };
    }

    private static boolean jetpack(ClassNode node, String parent, String render, String light) {
        return inherits(node, parent, "render", "getLightColor")
                && render.equals(fingerprint(node, "render")) && light.equals(fingerprint(node, "getLightColor"));
    }

    private static boolean inherits(ClassNode node, String parent, String... methods) {
        if (!node.superName.replace('/', '.').equals("net.minecraft.client.particle." + parent)) return false;
        var allowed = Set.of(methods);
        for (var method : node.methods) {
            if (!method.name.equals("<init>") && !allowed.contains(method.name)) return false;
        }
        return true;
    }
}

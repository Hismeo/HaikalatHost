package com.haikalat.host.bootstrap;

import org.objectweb.asm.tree.ClassNode;

import java.util.Set;

import static com.haikalat.host.bootstrap.MethodFingerprint.fingerprint;

/** Only extend the stock sprite route to mod classes if the inherited renderer is intact. */
public final class ParticleGuard {
    private static final Set<String> ROTATIONS = Set.of(
            "01748ad311de6173502da1642aab3f4a343a495eafa4df6cb291da768497e43e",
            "81f45e8cbc2e684bbd5a249ac6dffc08021d9a45ba2997260b557db1257cb018");
    private static volatile boolean stock;

    private ParticleGuard() {}

    public static boolean stock() { return stock; }

    static void verify(ClassNode node, Set<String> otherTargets) {
        stock = matches(node,otherTargets);
    }

    static boolean matches(ClassNode node, Set<String> otherTargets) {
        String pkg=node.name.substring(0,node.name.lastIndexOf('/')+1);
        for (String parent: new String[]{"Particle","SingleQuadParticle","TextureSheetParticle"}) {
            String name=pkg+parent;
            if (otherTargets.contains(name) || otherTargets.contains(name.replace('/','.'))) return false;
        }
        // Fingerprints include the method descriptor, so match both overloads in either order.
        int rotations=0;
        for (var method:node.methods) {
            if (!method.name.equals("renderRotatedQuad")) continue;
            if (!ROTATIONS.contains(fingerprint(node,method.name,method.desc))) return false;
            rotations++;
        }
        if (rotations!=ROTATIONS.size()) return false;
        return "554cde38b39fb0a36a209031c0b773b823b110bc154561cc17dfbce595d358e2".equals(fingerprint(node,"render"))
                && "57c728186d7f1d031918a9458ab89c2b208ecee117894be7b3ebf1d1880d7c86".equals(fingerprint(node,"renderVertex"))
                && "137dac932adc7b52b29ab253311467604a9c4e90ec34463896e8c1adb82eed18".equals(fingerprint(node,"getFacingCameraMode"))
                && "c6a83f83827b9548db0a115b9d79ac350495662c956c2d422f1a21ef29a131b7".equals(fingerprint(node,"getRenderBoundingBox"))
                && "3049cdf284d2cbd9c456e9096a1844444aba649f567980bd1674140b2cb157fb".equals(fingerprint(node,"getQuadSize"));
    }
}

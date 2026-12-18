package com.haikalat.host.transform.match;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.MethodInsnNode;

public enum Signature {
    BIND("glBindTexture", "(II)V"), ARRAYS("glDrawArrays", "(III)V");

    public static final String BRIDGE = "com/haikalat/host/asm/bridge/GlDispatch";
    private final String name;
    private final String descriptor;

    Signature(String name, String descriptor) {
        this.name = name;
        this.descriptor = descriptor;
    }

    public static Signature match(MethodInsnNode call) {
        if (call.getOpcode() != Opcodes.INVOKESTATIC || call.itf) return null;
        if (!call.owner.equals("org/lwjgl/opengl/GL11") && !call.owner.equals("org/lwjgl/opengl/GL11C")) return null;
        for (var s : values()) {
            if (s.name.equals(call.name) && s.descriptor.equals(call.desc)) return s;
        }
        return null;
    }

    public static boolean eligible(String name) {
        String binary = name.replace('/', '.');
        return binary.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
                && !binary.startsWith("com.haikalat.") && !binary.startsWith("com.kaleblangley.")
                && !binary.startsWith("org.lwjgl.") && !binary.startsWith("net.minecraft.")
                && !binary.startsWith("com.mojang.") && !binary.startsWith("net.neoforged.")
                && !binary.startsWith("cpw.mods.") && !binary.startsWith("org.objectweb.")
                && !binary.startsWith("java.") && !binary.startsWith("jdk.");
    }
}

package com.haikalat.host.bootstrap;

import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.HashSet;
import java.util.Set;

import static org.objectweb.asm.Opcodes.*;

/** Preserve the two non-cancelling world callbacks injected by GeckoLib 4.9.4.
 * Generated handler names vary with the installed mixins. Match the actual calls,
 * then check every other instruction against the stock world fingerprint. The
 * original method remains unchanged for the compatibility renderer. */
//TODO 说过的问题 我们应该有更通用的解决办法 比如说做一个fakelevelrender我觉得可能会多占用点内存之外没什么问题
final class GeckoWorldHooks {
    private static final String ORIGIN="software.bernie.geckolib.mixin.client.LevelRendererMixin";
    private static final String CALLBACK="Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;";
    private static final String BEGIN="host$beginGeckoWorld", END="host$endGeckoWorld";

    private GeckoWorldHooks() {}

    static boolean verify(ClassNode owner,String stock,boolean install) {
        MethodNode world=null;
        for (var method:owner.methods) {
            if (method.name.equals(BEGIN) || method.name.equals(END)) return false;
            if (!method.name.equals("renderLevel")) continue;
            if (world!=null) return false;
            world=method;
        }
        if (world==null || !world.desc.endsWith(")V")) return false;
        var ret=world.instructions.getLast();
        while (ret!=null && ret.getOpcode()<0) ret=ret.getPrevious();
        if (ret==null || ret.getOpcode()!=RETURN || !(ret.getPrevious() instanceof MethodInsnNode last)) return false;
        var first=world.instructions.getFirst();
        while (first!=null && first.getOpcode()<0) first=first.getNext();
        var tail=(AbstractInsnNode)last;
        for (int i=0;i<9 && tail!=null;i++) tail=tail.getPrevious();
        Set<AbstractInsnNode> hooks=new HashSet<>();
        String desc=world.desc.substring(0,world.desc.length()-2)+CALLBACK+")V";
        var begin=hook(owner,first,desc,"captureRenderedEntities",hooks);
        var end=hook(owner,tail,desc,"markWorldRenderEnd",hooks);
        if (begin==null || end!=last || hooks.size()!=20 ||
                !stock.equals(MethodFingerprint.hash(owner.name,world,world.instructions.getFirst(),hooks))) return false;
        if (install) {
            owner.methods.add(bridge(world.desc,BEGIN,begin));
            owner.methods.add(bridge(world.desc,END,end));
        }
        return true;
    }

    private static MethodInsnNode hook(ClassNode owner,AbstractInsnNode at,String desc,String name,
                                       Set<AbstractInsnNode> hooks) {
        // No internal labels, branches, captured locals or mutable callback object.
        for (int i=0;i<8;i++) {
            if (!(at instanceof VarInsnNode v) || v.var!=i || v.getOpcode()!=(i==2 ? ILOAD : ALOAD)) return null;
            hooks.add(at);
            at=at.getNext();
        }
        if (at==null || at.getOpcode()!=ACONST_NULL) return null;
        hooks.add(at);
        if (!(at.getNext() instanceof MethodInsnNode call) || call.getOpcode()!=INVOKEVIRTUAL
                || call.itf || !owner.name.equals(call.owner) || !desc.equals(call.desc)
                || !call.name.startsWith("handler$") || !call.name.endsWith("$geckolib$"+name)) return null;
        for (var method:owner.methods) {
            if (!method.name.equals(call.name) || !method.desc.equals(desc) || method.visibleAnnotations==null
                    || (method.access & (ACC_PUBLIC|ACC_STATIC|ACC_ABSTRACT))!=ACC_PUBLIC) continue;
            for (var annotation:method.visibleAnnotations) {
                if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;")
                        || annotation.values==null) continue;
                for (int i=0;i+1<annotation.values.size();i+=2) {
                    if ("mixin".equals(annotation.values.get(i)) && ORIGIN.equals(annotation.values.get(i+1))) {
                        hooks.add(call);
                        return call;
                    }
                }
            }
        }
        return null;
    }

    private static MethodNode bridge(String desc,String name,MethodInsnNode handler) {
        var method=new MethodNode(ACC_PUBLIC|ACC_SYNTHETIC,name,desc,null,null);
        for (int i=0;i<8;i++) method.instructions.add(new VarInsnNode(i==2 ? ILOAD : ALOAD,i));
        method.instructions.add(new InsnNode(ACONST_NULL));
        method.instructions.add(new MethodInsnNode(INVOKEVIRTUAL,handler.owner,handler.name,handler.desc,false));
        method.instructions.add(new InsnNode(RETURN));
        method.maxStack=9;
        method.maxLocals=8;
        return method;
    }
}

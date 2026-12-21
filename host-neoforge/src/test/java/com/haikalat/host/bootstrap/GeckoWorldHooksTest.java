package com.haikalat.host.bootstrap;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class GeckoWorldHooksTest {
    private static final String MIXIN="software.bernie.geckolib.mixin.client.LevelRendererMixin";

    private static ClassNode renderer() throws IOException {
        var node=new ClassNode();
        try (var in=GeckoWorldHooksTest.class.getResourceAsStream("/net/minecraft/client/renderer/LevelRenderer.class")) {
            assertNotNull(in);
            new ClassReader(in).accept(node,ClassReader.EXPAND_FRAMES);
        }
        return node;
    }

    private static MethodNode method(ClassNode node,String name) {
        return node.methods.stream().filter(m->m.name.equals(name)).findFirst().orElseThrow();
    }

    private static MethodInsnNode inject(ClassNode node,boolean head,String source) {
        var method=method(node,"renderLevel");
        String name="handler$zzq031$geckolib$"+(head ? "captureRenderedEntities" : "markWorldRenderEnd");
        String desc=method.desc.replace(")V","Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V");
        var handler=new MethodNode(ACC_PUBLIC,name,desc,null,null);
        var origin=handler.visitAnnotation("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;",true);
        origin.visit("mixin",source);
        origin.visitEnd();
        handler.instructions.add(new InsnNode(RETURN));
        node.methods.add(handler);
        var args=new InsnList();
        for (int i=0;i<8;i++) args.add(new VarInsnNode(i==2 ? ILOAD : ALOAD,i));
        args.add(new InsnNode(ACONST_NULL));
        var call=new MethodInsnNode(INVOKEVIRTUAL,node.name,name,desc,false);
        args.add(call);
        if (head) method.instructions.insert(args);
        else {
            var last=method.instructions.getLast();
            while (last.getOpcode()<0) last=last.getPrevious();
            assertEquals(RETURN,last.getOpcode());
            method.instructions.insertBefore(last,args);
        }
        return call;
    }

    @Test void forwardsBothRealHandlersWithoutEditingVanillaFallback() throws IOException {
        var node=renderer();
        var start=inject(node,true,MIXIN);
        var end=inject(node,false,MIXIN);
        var before=MethodFingerprint.fingerprint(node,"renderLevel");
        WorldRendererGuard.verify(node,false);
        assertFalse(WorldRendererGuard.accepted());
        WorldRendererGuard.verify(node,true);
        assertTrue(WorldRendererGuard.accepted());
        WorldRendererGuard.checkInjections(node);
        assertTrue(WorldRendererGuard.accepted());
        assertEquals(before,MethodFingerprint.fingerprint(node,"renderLevel"));
        for (var handler:List.of(start,end)) {
            var bridge=method(node,handler==start ? "host$beginGeckoWorld" : "host$endGeckoWorld");
            assertEquals(method(node,"renderLevel").desc,bridge.desc);
            assertEquals(11,bridge.instructions.size());
            var invocation=assertInstanceOf(MethodInsnNode.class,bridge.instructions.get(9));
            assertEquals(handler.name,invocation.name);
            assertEquals(handler.desc,invocation.desc);
            assertEquals(ACONST_NULL,invocation.getPrevious().getOpcode());
        }
    }

    @Test void rejectsMissingForeignAndChangedCallsAndPendingWrappers() throws IOException {
        var node=renderer();
        var start=inject(node,true,MIXIN);
        WorldRendererGuard.verify(node,true);
        assertFalse(WorldRendererGuard.accepted());
        var end=inject(node,false,"other.LevelRendererMixin");
        WorldRendererGuard.verify(node,true);
        assertFalse(WorldRendererGuard.accepted());
        method(node,end.name).visibleAnnotations.getFirst().values.set(1,MIXIN);
        var code=method(node,"renderLevel").instructions;
        var extra=new InsnNode(NOP);
        code.insert(start,extra);
        WorldRendererGuard.verify(node,true);
        assertFalse(WorldRendererGuard.accepted());
        code.remove(extra);
        var arg=(VarInsnNode)end.getPrevious().getPrevious();
        arg.var=6;
        WorldRendererGuard.verify(node,true);
        assertFalse(WorldRendererGuard.accepted());
        arg.var=7;
        WorldRendererGuard.verify(node,true);
        assertTrue(WorldRendererGuard.accepted());
        var wrapper=new MethodNode(ACC_PRIVATE,"wrapMethod$other",
                method(node,"renderLevel").desc.replace(")V","Ltest/Operation;)V"),null,null);
        node.methods.add(wrapper);
        WorldRendererGuard.checkInjections(node);
        assertFalse(WorldRendererGuard.accepted());
        assertTrue(node.methods.stream().noneMatch(m->m.name.startsWith("host$begin")));
    }
}

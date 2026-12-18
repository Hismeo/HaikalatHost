package com.haikalat.host.transform;

import com.haikalat.host.transform.match.Signature;
import com.haikalat.host.transform.rewrite.CallbackSites;
import com.haikalat.host.transform.scan.ModScan;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;
import static org.junit.jupiter.api.Assertions.*;

class CallbackSitesTest {
    static final String EVENT="(Lnet/neoforged/neoforge/client/event/RenderLevelStageEvent;)V";
    static final String GL="org/lwjgl/opengl/GL11";

    @Test void onlyTheMatchingBranchMayHandOffAnUnknownHelper() {
        String event=EVENT.substring(2,EVENT.length()-3), stage=event+"$Stage";
        for (boolean earlyReturn:List.of(true,false)) {
            var node=fixture();
            var m=node.methods.getFirst();
            m.instructions.clear();
            var body=new org.objectweb.asm.Label();
            m.visitVarInsn(Opcodes.ALOAD,0);
            m.visitMethodInsn(Opcodes.INVOKEVIRTUAL,event,"getStage","()L"+stage+";",false);
            m.visitFieldInsn(Opcodes.GETSTATIC,stage,"AFTER_SKY","L"+stage+";");
            m.visitJumpInsn(Opcodes.IF_ACMPEQ,body);
            if (!earlyReturn) m.visitMethodInsn(Opcodes.INVOKESTATIC,"example/Other","touch","()V",false);
            m.visitInsn(Opcodes.RETURN);
            m.visitLabel(body);
            m.visitMethodInsn(Opcodes.INVOKESTATIC,"example/Other","draw","()V",false);
            var call=m.instructions.getLast();
            m.visitInsn(Opcodes.RETURN);
            assertEquals(earlyReturn,new CallbackSites(node).rewrite());
            if (earlyReturn) {
                var guard=assertInstanceOf(MethodInsnNode.class,call.getPrevious());
                assertEquals("beforeUnknown",guard.name);
                assertEquals(Signature.BRIDGE,guard.owner);
                assertSame(body.info,guard.getPrevious());
            }
        }
    }

    private static ClassNode fixture() {
        var node = new ClassNode();
        node.name="example/Stage";
        node.superName="java/lang/Object";
        var m=new MethodNode(Opcodes.ACC_PUBLIC|Opcodes.ACC_STATIC,"stage",EVENT,null,null);
        m.visibleAnnotations=new ArrayList<>(List.of(new AnnotationNode("Lnet/neoforged/bus/api/SubscribeEvent;")));
        m.visitInsn(Opcodes.RETURN);
        node.methods.add(m);
        return node;
    }

    private static MethodInsnNode add(ClassNode node,String owner,String method,String descriptor) {
        var call=new MethodInsnNode(Opcodes.INVOKESTATIC,owner,method,descriptor,false);
        var instructions=node.methods.getFirst().instructions;
        instructions.insertBefore(instructions.getLast(),call);
        return call;
    }

    @Test void completeDescriptorsOnly() {
        for (String desc:List.of("(I)V","(IJ)V","(II)I","(III)V")) {
            assertNull(Signature.match(add(fixture(),GL,"glBindTexture",desc)));
        }
        assertNull(Signature.match(add(fixture(),GL,"nglBindTexture","(II)V")));
        assertNull(Signature.match(add(fixture(),"unknown/GL11","glBindTexture","(II)V")));
        assertEquals(Signature.ARRAYS,Signature.match(add(fixture(),GL+"C","glDrawArrays","(III)V")));
    }

    @Test void argumentsAndCallCountAreUnchangedAndTransformerIsIdempotent() {
        var node=fixture();
        var bind=add(node,GL,"glBindTexture","(II)V");
        var arrays=add(node,GL+"C","glDrawArrays","(III)V");
        var list=node.methods.getFirst().instructions;
        assertTrue(new CallbackSites(node).rewrite());
        assertFalse(new CallbackSites(node).rewrite());
        assertEquals(3,list.size());
        assertSame(bind,list.get(0));
        assertSame(arrays,list.get(1));
        assertEquals(Signature.BRIDGE,bind.owner);
        assertEquals(Signature.BRIDGE,arrays.owner);
        assertEquals("glDrawArraysC",arrays.name);
        assertEquals("(III)V",arrays.desc);
    }

    @Test void unknownReadsHandlesOrNativeFunctionsBlockTheEntireCallback() {
        for (String method:List.of("glReadPixels","glDeleteBuffers","nglDrawArrays","glGetError")) {
            var node=fixture();
            var first=add(node,GL,"glBindTexture","(II)V");
            add(node,GL,method,"()V");
            assertFalse(new CallbackSites(node).rewrite());
            assertEquals(GL,first.owner);
            assertNull(node.visibleAnnotations);
        }
        var node=fixture();
        add(node,"java/lang/reflect/Method","invoke","()V");
        assertFalse(new CallbackSites(node).rewrite());
        node=fixture();
        node.methods.getFirst().access|=Opcodes.ACC_NATIVE;
        assertFalse(new CallbackSites(node).rewrite());
        node=fixture();
        node.methods.getFirst().instructions.insert(new InvokeDynamicInsnNode("get","()V",
                new org.objectweb.asm.Handle(Opcodes.H_INVOKESTATIC,"test/Target","bootstrap","()V",false)));
        assertFalse(new CallbackSites(node).rewrite());
    }

    @Test void emptyCallbackAndLocalHelperCanBeCertified() {
        var empty=fixture();
        assertTrue(new CallbackSites(empty).rewrite());
        assertEquals(1,empty.methods.getFirst().instructions.size());
        var node=fixture();
        add(node,node.name,"helper","()V");
        var m=new MethodNode(Opcodes.ACC_PRIVATE|Opcodes.ACC_STATIC,"helper","()V",null,null);
        m.visitMethodInsn(Opcodes.INVOKESTATIC,GL,"glDrawArrays","(III)V",false);
        m.visitInsn(Opcodes.RETURN);
        node.methods.add(m);
        assertTrue(new CallbackSites(node).rewrite());
        assertEquals(Signature.BRIDGE,((MethodInsnNode)m.instructions.getFirst()).owner);
    }

    @Test void hostLibrariesAndGameAreNeverTargets() {
        for (String name:List.of("com.haikalat.host.asm.bridge.GlDispatch","com.kaleblangley.haikalat.Program",
                "net.minecraft.client.Main","net.neoforged.bus.ListenerList","org.lwjgl.opengl.GL11",
                "com.haikalat.host.transform.SiteCore","java.lang.String","com.mojang.blaze3d.Test","*"))
            assertFalse(Signature.eligible(name),name);
    }

    private static byte[] archive(String name,byte[] bytes) throws IOException {
        var out=new ByteArrayOutputStream();
        try (var zip=new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(bytes);
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    @Test void nestedDependenciesDuplicatesAndMalformedArchivesFailClosed(@TempDir Path dir) throws IOException {
        byte[] nested=archive("example/Stage.class",new byte[0]);
        Files.write(dir.resolve("root.jar"),archive("META-INF/jarjar/dep.jar",nested));
        assertEquals(Set.of("example.Stage"),new ModScan().scan(dir,"example.Stage,other.Missing"));
        Files.write(dir.resolve("dupe.jar"),nested);
        assertTrue(new ModScan().scan(dir,"example.Stage").isEmpty());
        Files.write(dir.resolve("dupe.jar"),new byte[]{1});
        assertTrue(new ModScan().scan(dir,"example.Stage").isEmpty());
    }

    @Test void serviceNameMatchesLoadingSourceSet() throws IOException {
        String service="META-INF/services/net.neoforged.neoforgespi.coremod.ICoreMod";
        try (var in=getClass().getClassLoader().getResourceAsStream(service)) {
            assertNotNull(in);
            assertEquals(SiteCore.class.getName(),new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).trim());
        }
    }
}

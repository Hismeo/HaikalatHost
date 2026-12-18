package com.haikalat.host.transform.rewrite;

import com.haikalat.host.transform.match.Signature;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Recognize a direct stage identity check followed by an immediate return on
 * mismatch. All code on the matching path stays native, even its first call. */
record StageBranch(MethodNode method, AbstractInsnNode entry) {
    private static final String EVENT="net/neoforged/neoforge/client/event/RenderLevelStageEvent";
    private static final String STAGE=EVENT+"$Stage";

    static StageBranch match(MethodNode method) {
        if ((method.access & (ACC_NATIVE|ACC_ABSTRACT|ACC_STATIC|ACC_SYNCHRONIZED))!=ACC_STATIC
                || !method.desc.equals("(L"+EVENT+";)V") || !method.tryCatchBlocks.isEmpty()) return null;
        AbstractInsnNode first=next(method.instructions.getFirst());
        boolean reversed=constant(first);
        if (reversed) first=next(first.getNext());
        if (!(first instanceof VarInsnNode argument) || argument.getOpcode()!=ALOAD || argument.var!=0) return null;
        if (!(next(first.getNext()) instanceof MethodInsnNode read) || read.getOpcode()!=INVOKEVIRTUAL
                || read.itf || !read.owner.equals(EVENT) || !read.name.equals("getStage")
                || !read.desc.equals("()L"+STAGE+";")) return null;
        AbstractInsnNode test=next(read.getNext());
        if (!reversed) {
            if (!constant(test)) return null;
            test=next(test.getNext());
        }
        if (!(test instanceof JumpInsnNode jump)) return null;
        boolean onMatch=jump.getOpcode()==IF_ACMPEQ;
        if (!onMatch && jump.getOpcode()!=IF_ACMPNE) return null;
        var miss=next(onMatch ? jump.getNext() : jump.label);
        var body=next(onMatch ? jump.label : jump.getNext());
        if (miss==null || miss.getOpcode()!=RETURN || body==null || body.getOpcode()==RETURN
                || method.instructions.indexOf(body)<=method.instructions.indexOf(jump)) return null;
        return new StageBranch(method,body);
    }

    private static boolean constant(AbstractInsnNode node) {
        return node instanceof FieldInsnNode field && field.getOpcode()==GETSTATIC
                && field.owner.equals(STAGE) && field.desc.equals("L"+STAGE+";");
    }

    private static AbstractInsnNode next(AbstractInsnNode node) {
        while (node!=null && node.getOpcode()<0) node=node.getNext();
        return node;
    }

    void install() {
        method.instructions.insertBefore(entry,new MethodInsnNode(INVOKESTATIC,Signature.BRIDGE,"beforeUnknown","()V",false));
    }
}

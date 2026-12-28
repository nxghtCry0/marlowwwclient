package com.eclipseware.imnotcheatingyouare.client.inject;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

class HooksTest implements Opcodes {
    private static final String BRIDGE = "mixinextras$bridge$get$1";
    private static final String WRAPPED = "run$mixinextras$wrapped$2";

    @Test
    void findsACallInTheOriginalMethod() {
        assertEquals(List.of("run"), hooked("run", 1));
    }

    @Test
    void followsACallMovedIntoABridge() {
        assertEquals(List.of(BRIDGE), hooked("run", 2));
    }

    @Test
    void followsABridgeInsideAWrappedMethod() {
        assertEquals(List.of(BRIDGE), hooked(WRAPPED, 2));
    }

    @Test
    void countsCallsInsideAWrappedMethod() {
        assertEquals(List.of(WRAPPED), hooked(WRAPPED, 0));
    }

    private static List<String> hooked(String body, int ordinal) {
        Hooks.PROBLEMS.clear();
        Hooks.Hook hook = new Hooks.Hook(0, "CALL_RESULT", "Game", "run", "()V", "Holder", "handler",
                "(LGame;Ljava/lang/Object;)Ljava/lang/Object;", 0, ordinal, "Option", "get", "()Ljava/lang/Object;");
        ClassNode node = new ClassNode();
        new ClassReader(Hooks.apply(game(body), List.of(hook))).accept(node, 0);
        assertTrue(Hooks.PROBLEMS.isEmpty());
        List<String> methods = new ArrayList<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && call.name.equals("invokeExact")) {
                    methods.add(method.name);
                }
            }
        }
        return methods;
    }

    private static byte[] game(String body) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(V21, ACC_PUBLIC, "Game", null, "java/lang/Object", null);
        if (!body.equals("run")) {
            MethodVisitor outer = writer.visitMethod(ACC_PUBLIC, "run", "()V", null, null);
            outer.visitCode();
            outer.visitVarInsn(ALOAD, 0);
            outer.visitMethodInsn(INVOKEVIRTUAL, "Game", body, "()V", false);
            outer.visitInsn(RETURN);
            outer.visitMaxs(0, 0);
            outer.visitEnd();
        }
        MethodVisitor run = writer.visitMethod(ACC_PRIVATE, body, "()V", null, null);
        run.visitCode();
        get(run);
        get(run);
        Type erased = Type.getMethodType("([Ljava/lang/Object;)Ljava/lang/Object;");
        Handle factory = new Handle(H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory",
                "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                        + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
                        + "Ljava/lang/invoke/CallSite;", false);
        run.visitInvokeDynamicInsn("call", "()LOperation;", factory, erased,
                new Handle(H_INVOKESTATIC, "Game", BRIDGE, erased.getDescriptor(), false), erased);
        run.visitInsn(POP);
        run.visitInsn(RETURN);
        run.visitMaxs(0, 0);
        run.visitEnd();
        MethodVisitor bridge = writer.visitMethod(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, BRIDGE, erased.getDescriptor(), null, null);
        bridge.visitCode();
        get(bridge);
        bridge.visitInsn(ACONST_NULL);
        bridge.visitInsn(ARETURN);
        bridge.visitMaxs(0, 0);
        bridge.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void get(MethodVisitor method) {
        method.visitMethodInsn(INVOKESTATIC, "Option", "get", "()Ljava/lang/Object;", false);
        method.visitInsn(POP);
    }
}

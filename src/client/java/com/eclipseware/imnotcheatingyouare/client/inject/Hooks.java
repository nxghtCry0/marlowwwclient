package com.eclipseware.imnotcheatingyouare.client.inject;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

public final class Hooks implements Opcodes {
    record Hook(int index, String kind, String owner, String method, String desc, String holder,
                String handler, String handlerDesc, int argument, int ordinal, String atOwner, String atName, String atDesc) {
    }

    static final List<String> PROBLEMS = new ArrayList<>();

    private static final Map<String, List<Hook>> BY_CLASS = new LinkedHashMap<>();
    private static final String PROPERTY = "java.vm.hooks." + Long.toHexString(System.nanoTime());

    private Hooks() {
    }

    static List<Hook> read() throws IOException {
        List<Hook> hooks = new ArrayList<>();
        try (var in = Hooks.class.getResourceAsStream("/hooks.txt")) {
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String[] p = line.split("\t", -1);
                hooks.add(new Hook(hooks.size(), p[0], p[1], p[2], p[3], p[4], p[5], p[6],
                        Integer.parseInt(p[7]), Integer.parseInt(p[8]), p[9], p[10], p[11]));
            }
        }
        return hooks;
    }

    static Class<?>[] prepare() throws Exception {
        ClassLoader loader = Hooks.class.getClassLoader();
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        List<MethodHandle> handlers = new ArrayList<>();
        for (Hook hook : read()) {
            handlers.add(lookup.findStatic(Class.forName(hook.holder.replace('/', '.'), false, loader), hook.handler,
                    MethodType.fromMethodDescriptorString(hook.handlerDesc, loader)));
            BY_CLASS.computeIfAbsent(hook.owner, k -> new ArrayList<>()).add(hook);
        }
        System.getProperties().put(PROPERTY, handlers);
        List<Class<?>> targets = new ArrayList<>();
        for (String name : BY_CLASS.keySet()) {
            targets.add(Class.forName(name.replace('/', '.'), false, loader));
        }
        return targets.toArray(Class<?>[]::new);
    }

    static void forget() {
        System.getProperties().remove(PROPERTY);
    }

    static byte[] transform(String name, byte[] original) {
        List<Hook> hooks = BY_CLASS.get(name);
        if (hooks == null) {
            return null;
        }
        try {
            return apply(original, hooks);
        } catch (Throwable t) {
            PROBLEMS.add(name + ": " + t);
            t.printStackTrace();
            return null;
        }
    }

    static byte[] apply(byte[] original, List<Hook> hooks) {
        ClassNode node = new ClassNode();
        new ClassReader(original).accept(node, ClassReader.EXPAND_FRAMES);
        List<Hook> ordered = new ArrayList<>(hooks);
        ordered.sort(Comparator.comparing(hook -> !hook.kind.startsWith("HEAD")));
        Map<MethodNode, Integer> kept = new HashMap<>();
        for (Hook hook : ordered) {
            MethodNode method = null;
            for (MethodNode m : node.methods) {
                if (m.name.equals(hook.method) && m.desc.equals(hook.desc)) {
                    method = m;
                }
            }
            if (method == null || !new Placer(node, method, hook, kept).place()) {
                PROBLEMS.add(hook.holder + "." + hook.handler + " -> " + hook.owner + "." + hook.method);
            }
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private record Place(MethodNode method, MethodInsnNode call) {
    }

    private static final class Placer {
        private static final String BRIDGE = "mixinextras$bridge$";
        private static final String WRAPPED = "mixinextras$wrapped$";
        private final ClassNode node;
        private final String owner;
        private final MethodNode method;
        private final Hook hook;
        private final boolean isStatic;
        private boolean wantsSelf;
        private final Type[] arguments;
        private final Type result;
        private final InsnList code = new InsnList();
        private final Map<MethodNode, Integer> kept;
        private int firstSlot;

        Placer(ClassNode node, MethodNode method, Hook hook, Map<MethodNode, Integer> kept) {
            this.kept = kept;
            this.node = node;
            this.owner = node.name;
            this.method = method;
            this.hook = hook;
            this.isStatic = (method.access & ACC_STATIC) != 0;
            this.wantsSelf = !isStatic;
            this.arguments = Type.getArgumentTypes(method.desc);
            this.result = Type.getReturnType(method.desc);
        }

        boolean place() {
            switch (hook.kind) {
                case "HEAD" -> {
                    call();
                    atStart();
                    return true;
                }
                case "HEAD_CANCEL" -> {
                    call();
                    returnIfCancelled();
                    atStart();
                    return true;
                }
                case "HEAD_ARGUMENT" -> {
                    int slot = slot(hook.argument);
                    Type type = arguments[hook.argument];
                    loadHandler();
                    loadSelf();
                    code.add(new VarInsnNode(type.getOpcode(ILOAD), slot));
                    invoke();
                    code.add(new VarInsnNode(type.getOpcode(ISTORE), slot));
                    atStart();
                    return true;
                }
                case "SYNCHRONIZED" -> {
                    synchronize();
                    return true;
                }
                case "RETURN", "TAIL" -> {
                    keep();
                    return beforeReturns();
                }
                default -> {
                    keep();
                    return aroundCall();
                }
            }
        }

        private void atStart() {
            if (!(code.getLast() instanceof MarkedNop)) {
                code.add(new MarkedNop());
            }
            method.instructions.insertBefore(firstReal(), code);
        }

        private AbstractInsnNode firstReal() {
            for (AbstractInsnNode i = method.instructions.getFirst(); i != null; i = i.getNext()) {
                if (i.getOpcode() >= 0 && !(i instanceof MarkedNop)) {
                    AbstractInsnNode last = lastMark();
                    return last == null ? i : last.getNext();
                }
            }
            throw new IllegalStateException("empty method");
        }

        private AbstractInsnNode lastMark() {
            AbstractInsnNode mark = null;
            for (AbstractInsnNode i : method.instructions) {
                if (i instanceof MarkedNop) {
                    mark = i;
                }
            }
            return mark;
        }

        private void keep() {
            Integer known = kept.get(method);
            if (known != null) {
                firstSlot = known;
                return;
            }
            int copies = method.maxLocals;
            for (int i = 0; i < arguments.length; i++) {
                Type type = arguments[i];
                code.add(new VarInsnNode(type.getOpcode(ILOAD), slot(i)));
                code.add(new VarInsnNode(type.getOpcode(ISTORE), copies + slot(i)));
            }
            if (!isStatic) {
                code.add(new VarInsnNode(ALOAD, 0));
                code.add(new VarInsnNode(ASTORE, copies));
            }
            method.maxLocals += slot(arguments.length);
            extendFrames(copies, startLocals());
            method.instructions.insert(code);
            firstSlot = copies;
            kept.put(method, copies);
        }

        private void extendFrames(int slot, Object... added) {
            for (AbstractInsnNode i : method.instructions) {
                if (i instanceof FrameNode frame) {
                    List<Object> locals = new ArrayList<>(frame.local);
                    int size = 0;
                    for (Object local : locals) {
                        size += local == LONG || local == DOUBLE ? 2 : 1;
                    }
                    for (; size < slot; size++) {
                        locals.add(TOP);
                    }
                    locals.addAll(Arrays.asList(added));
                    frame.local = locals;
                }
            }
        }

        private int slot(int argument) {
            int slot = firstSlot + (isStatic ? 0 : 1);
            for (int i = 0; i < argument; i++) {
                slot += arguments[i].getSize();
            }
            return slot;
        }

        private void loadSelf() {
            if (wantsSelf) {
                code.add(isStatic ? new InsnNode(ACONST_NULL) : new VarInsnNode(ALOAD, firstSlot));
            }
        }

        private void loadHandler() {
            Handle invoke = new Handle(H_INVOKESTATIC, "java/lang/invoke/ConstantBootstraps", "invoke",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;"
                            + "Ljava/lang/invoke/MethodHandle;[Ljava/lang/Object;)Ljava/lang/Object;", false);
            ConstantDynamic properties = new ConstantDynamic("p", "Ljava/util/Properties;", invoke,
                    new Handle(H_INVOKESTATIC, "java/lang/System", "getProperties", "()Ljava/util/Properties;", false));
            ConstantDynamic handlers = new ConstantDynamic("h", "Ljava/util/List;", invoke,
                    new Handle(H_INVOKEVIRTUAL, "java/util/Properties", "get",
                            "(Ljava/lang/Object;)Ljava/lang/Object;", false), properties, PROPERTY);
            code.add(new LdcInsnNode(new ConstantDynamic("m", "Ljava/lang/invoke/MethodHandle;", invoke,
                    new Handle(H_INVOKEINTERFACE, "java/util/List", "get", "(I)Ljava/lang/Object;", true),
                    handlers, hook.index)));
        }

        private void invoke() {
            code.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invokeExact", hook.handlerDesc, false));
        }

        private void call() {
            loadHandler();
            loadSelf();
            if (hook.argument == 1) {
                for (int i = 0; i < arguments.length; i++) {
                    code.add(new VarInsnNode(arguments[i].getOpcode(ILOAD), slot(i)));
                }
            }
            invoke();
        }

        private void returnIfCancelled() {
            LabelNode go = new LabelNode();
            if (result.getSort() == Type.VOID) {
                code.add(new JumpInsnNode(IFEQ, go));
                code.add(new InsnNode(RETURN));
                frame(go);
                return;
            }
            int temp = method.maxLocals++;
            code.add(new InsnNode(DUP));
            code.add(new VarInsnNode(ASTORE, temp));
            code.add(new JumpInsnNode(IFNULL, go));
            code.add(new VarInsnNode(ALOAD, temp));
            code.add(new InsnNode(ICONST_0));
            code.add(new InsnNode(AALOAD));
            unbox(result);
            code.add(new InsnNode(result.getOpcode(IRETURN)));
            frame(go);
        }

        private void frame(LabelNode label) {
            code.add(label);
            code.add(new FrameNode(F_NEW, startLocals().length, startLocals(), 0, new Object[0]));
            code.add(new MarkedNop());
        }

        private Object[] startLocals() {
            List<Object> locals = new ArrayList<>();
            if (!isStatic) {
                locals.add(owner);
            }
            for (Type type : arguments) {
                locals.add(switch (type.getSort()) {
                    case Type.LONG -> LONG;
                    case Type.DOUBLE -> DOUBLE;
                    case Type.FLOAT -> FLOAT;
                    case Type.OBJECT, Type.ARRAY -> type.getInternalName();
                    default -> INTEGER;
                });
            }
            return locals.toArray();
        }

        private void unbox(Type type) {
            String box = switch (type.getSort()) {
                case Type.BOOLEAN -> "java/lang/Boolean";
                case Type.CHAR -> "java/lang/Character";
                case Type.BYTE -> "java/lang/Byte";
                case Type.SHORT -> "java/lang/Short";
                case Type.INT -> "java/lang/Integer";
                case Type.LONG -> "java/lang/Long";
                case Type.FLOAT -> "java/lang/Float";
                case Type.DOUBLE -> "java/lang/Double";
                default -> null;
            };
            code.add(new TypeInsnNode(CHECKCAST, box != null ? box : type.getInternalName()));
            if (box != null) {
                code.add(new MethodInsnNode(INVOKEVIRTUAL, box, type.getClassName() + "Value", "()" + type.getDescriptor(), false));
            }
        }

        private boolean beforeReturns() {
            List<AbstractInsnNode> returns = new ArrayList<>();
            for (AbstractInsnNode i : method.instructions) {
                if (i.getOpcode() == result.getOpcode(IRETURN) && !returnsEarly(i)) {
                    returns.add(i);
                }
            }
            if (hook.kind.equals("TAIL") && returns.size() > 1) {
                returns = returns.subList(returns.size() - 1, returns.size());
            }
            boolean value = result.getSort() != Type.VOID;
            int temp = method.maxLocals;
            method.maxLocals += result.getSize();
            for (AbstractInsnNode at : returns) {
                code.clear();
                if (value) {
                    code.add(new VarInsnNode(result.getOpcode(ISTORE), temp));
                }
                loadHandler();
                loadSelf();
                if (hook.argument == 1) {
                    for (int i = 0; i < arguments.length; i++) {
                        code.add(new VarInsnNode(arguments[i].getOpcode(ILOAD), slot(i)));
                    }
                }
                if (value) {
                    code.add(new VarInsnNode(result.getOpcode(ILOAD), temp));
                }
                invoke();
                method.instructions.insertBefore(at, code);
            }
            return !returns.isEmpty();
        }

        private boolean returnsEarly(AbstractInsnNode at) {
            for (AbstractInsnNode i = at; i != null; i = i.getNext()) {
                if (i instanceof MarkedNop) {
                    return true;
                }
            }
            return false;
        }

        private boolean aroundCall() {
            int seen = 0;
            boolean placed = false;
            for (MethodNode body : bodies()) {
                for (AbstractInsnNode i : body.instructions.toArray()) {
                    List<Place> places = new ArrayList<>();
                    find(body, i, places, new HashSet<>());
                    if (places.isEmpty() || hook.ordinal >= 0 && seen++ != hook.ordinal) {
                        continue;
                    }
                    placed = true;
                    if (hook.kind.equals("BEFORE_CALL")) {
                        Placer placer = inside(body);
                        placer.code.clear();
                        placer.call();
                        body.instructions.insertBefore(i, placer.code);
                        continue;
                    }
                    for (Place place : places) {
                        inside(place.method).change(place.call);
                    }
                }
            }
            return placed;
        }

        private List<MethodNode> bodies() {
            List<MethodNode> bodies = new ArrayList<>();
            for (MethodNode m : node.methods) {
                if (m == method || m.desc.equals(method.desc) && m.name.startsWith(method.name + "$" + WRAPPED)) {
                    bodies.add(m);
                }
            }
            return bodies;
        }

        private Placer inside(MethodNode other) {
            if (other == method) {
                return this;
            }
            Placer placer = new Placer(node, other, hook, kept);
            placer.wantsSelf = wantsSelf;
            placer.keep();
            return placer;
        }

        private void find(MethodNode in, AbstractInsnNode at, List<Place> places, Set<MethodNode> visited) {
            if (at instanceof MethodInsnNode call && call.owner.equals(hook.atOwner)
                    && call.name.equals(hook.atName) && call.desc.equals(hook.atDesc)) {
                places.add(new Place(in, call));
                return;
            }
            MethodNode moved = movedTo(at);
            if (moved != null && visited.add(moved)) {
                for (AbstractInsnNode i : moved.instructions) {
                    find(moved, i, places, visited);
                }
            }
        }

        private MethodNode movedTo(AbstractInsnNode at) {
            if (at instanceof MethodInsnNode call && call.owner.equals(owner)
                    && (call.name.startsWith("redirect$") || call.name.contains(BRIDGE))) {
                return method(call.name, call.desc);
            }
            if (at instanceof InvokeDynamicInsnNode lambda) {
                for (Object argument : lambda.bsmArgs) {
                    if (argument instanceof Handle handle && handle.getOwner().equals(owner)
                            && handle.getName().contains(BRIDGE)) {
                        return method(handle.getName(), handle.getDesc());
                    }
                }
            }
            return null;
        }

        private MethodNode method(String name, String desc) {
            for (MethodNode m : node.methods) {
                if (m.name.equals(name) && m.desc.equals(desc)) {
                    return m;
                }
            }
            return null;
        }

        private void change(MethodInsnNode target) {
            code.clear();
            switch (hook.kind) {
                case "CALL_ARGUMENT" -> {
                    Type[] types = Type.getArgumentTypes(target.desc);
                    int[] temps = spill(types, hook.argument);
                    loadHandler();
                    loadSelf();
                    code.add(new VarInsnNode(types[hook.argument].getOpcode(ILOAD), temps[hook.argument]));
                    invoke();
                    for (int a = hook.argument + 1; a < types.length; a++) {
                        code.add(new VarInsnNode(types[a].getOpcode(ILOAD), temps[a]));
                    }
                    method.instructions.insertBefore(target, code);
                }
                case "CALL_RESULT" -> {
                    Type type = Type.getReturnType(target.desc);
                    int temp = method.maxLocals;
                    method.maxLocals += type.getSize();
                    code.add(new VarInsnNode(type.getOpcode(ISTORE), temp));
                    loadHandler();
                    loadSelf();
                    code.add(new VarInsnNode(type.getOpcode(ILOAD), temp));
                    invoke();
                    method.instructions.insert(target, code);
                }
                case "REPLACE_CALL" -> {
                    List<Type> all = new ArrayList<>(Arrays.asList(Type.getArgumentTypes(target.desc)));
                    if (target.getOpcode() != INVOKESTATIC) {
                        all.add(0, Type.getObjectType(target.owner));
                    }
                    Type[] types = all.toArray(Type[]::new);
                    int[] temps = spill(types, 0);
                    loadHandler();
                    loadSelf();
                    for (int a = 0; a < types.length; a++) {
                        code.add(new VarInsnNode(types[a].getOpcode(ILOAD), temps[a]));
                    }
                    invoke();
                    method.instructions.insertBefore(target, code);
                    method.instructions.remove(target);
                }
                default -> throw new IllegalStateException(hook.kind);
            }
        }

        private int[] spill(Type[] types, int from) {
            int[] temps = new int[types.length];
            for (int a = types.length - 1; a >= from; a--) {
                temps[a] = method.maxLocals;
                method.maxLocals += types[a].getSize();
                code.add(new VarInsnNode(types[a].getOpcode(ISTORE), temps[a]));
            }
            return temps;
        }

        private void synchronize() {
            int lock = method.maxLocals++;
            LabelNode begin = new LabelNode();
            LabelNode start = begin;
            LabelNode end = new LabelNode();
            for (AbstractInsnNode i : method.instructions.toArray()) {
                if (i.getOpcode() == result.getOpcode(IRETURN)) {
                    LabelNode off = new LabelNode();
                    LabelNode on = new LabelNode();
                    InsnList unlock = new InsnList();
                    unlock.add(new VarInsnNode(ALOAD, lock));
                    unlock.add(new InsnNode(MONITOREXIT));
                    unlock.add(off);
                    method.instructions.insertBefore(i, unlock);
                    method.instructions.insert(i, on);
                    method.tryCatchBlocks.add(new TryCatchBlockNode(start, off, end, null));
                    start = on;
                }
            }
            loadHandler();
            invoke();
            code.add(new InsnNode(DUP));
            code.add(new VarInsnNode(ASTORE, lock));
            code.add(new InsnNode(MONITORENTER));
            code.add(begin);
            atStart();

            List<Object> locals = new ArrayList<>(Collections.nCopies(lock, TOP));
            locals.add("java/lang/Object");
            extendFrames(lock, "java/lang/Object");
            InsnList tail = new InsnList();
            tail.add(end);
            tail.add(new FrameNode(F_NEW, locals.size(), locals.toArray(), 1, new Object[] {"java/lang/Throwable"}));
            tail.add(new VarInsnNode(ALOAD, lock));
            tail.add(new InsnNode(MONITOREXIT));
            tail.add(new InsnNode(ATHROW));
            method.instructions.add(tail);
        }
    }

    private static final class MarkedNop extends InsnNode {
        MarkedNop() {
            super(NOP);
        }
    }
}

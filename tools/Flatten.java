import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

public final class Flatten implements Opcodes {
    static final String PACKAGE = "com/eclipseware/imnotcheatingyouare/";
    static final String MIXINS = PACKAGE + "mixin/client/";
    static final String BOOT = PACKAGE + "client/inject/Boot";
    static final String TABLE = PACKAGE + "client/inject/HookTable";
    static final Handle LINK = new Handle(H_INVOKESTATIC, PACKAGE + "client/inject/Access", "link",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                    + "ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/invoke/CallSite;", false);
    static final String CI = "org/spongepowered/asm/mixin/injection/callback/CallbackInfo";
    static final String CIR = CI + "Returnable";

    static final Map<String, ClassNode> game = new HashMap<>();
    static final Map<String, ClassNode> ours = new TreeMap<>();
    static final List<String> errors = new ArrayList<>();

    public static void main(String[] args) throws IOException {
        if (args[0].equals("finish")) {
            finish(Path.of(args[1]), Path.of(args[2]));
            return;
        }
        load(Path.of(args[1]), ours, 0);
        load(Path.of(args[3]), game, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
        flatten(Path.of(args[2]), Files.readString(Path.of(args[4])));
    }

    static void load(Path jar, Map<String, ClassNode> into, int flags) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                if (entry.getName().endsWith(".class")) {
                    ClassNode node = new ClassNode();
                    new ClassReader(zip.getInputStream(entry).readAllBytes()).accept(node, flags | ClassReader.EXPAND_FRAMES);
                    into.put(node.name, node);
                }
            }
        }
    }

    static void save(Path jar, Map<String, ClassNode> classes, Map<String, byte[]> extra) throws IOException {
        if (!errors.isEmpty()) {
            errors.forEach(System.err::println);
            System.exit(1);
        }
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (ClassNode node : classes.values()) {
                ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(writer);
                out.putNextEntry(new ZipEntry(node.name + ".class"));
                out.write(writer.toByteArray());
            }
            for (Map.Entry<String, byte[]> file : extra.entrySet()) {
                out.putNextEntry(new ZipEntry(file.getKey()));
                out.write(file.getValue());
            }
        }
    }


    record Hook(String kind, Handle target, Handle handler, int argument, int ordinal, Handle at) {
    }

    static void flatten(Path out, String config) throws IOException {
        Map<String, String> renames = new HashMap<>();
        List<ClassNode> accessors = new ArrayList<>();
        List<ClassNode> mixins = new ArrayList<>();
        for (ClassNode node : ours.values()) {
            if (node.name.startsWith(MIXINS) && annotation(node.invisibleAnnotations, "Mixin") != null) {
                if (!config.contains(listed(node))) {
                    errors.add(node.name + " is not listed in the mixin config");
                }
                String target = target(node);
                if (target == null || !game.containsKey(target)) {
                    errors.add(node.name + ": no such game class: " + target);
                    continue;
                }
                renames.put(node.name, target);
                ((node.access & ACC_INTERFACE) != 0 ? accessors : mixins).add(node);
            }
        }
        for (ClassNode node : accessors) {
            accessor(node, renames.get(node.name));
        }
        List<Hook> hooks = new ArrayList<>();
        mixins.sort(Comparator.comparingInt(node -> config.indexOf(listed(node))));
        for (ClassNode node : mixins) {
            mixin(node, renames.get(node.name), hooks);
        }

        for (ClassNode node : ours.values()) {
            for (MethodNode method : node.methods) {
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof MethodInsnNode call && call.getOpcode() == INVOKEINTERFACE && renames.containsKey(call.owner)) {
                        call.setOpcode(INVOKESTATIC);
                        call.itf = false;
                        call.desc = withSelf(call.desc, call.owner);
                        call.owner += "$H";
                    }
                }
            }
        }
        ours.put(TABLE, table(hooks));
        Map<String, ClassNode> renamed = new TreeMap<>();
        for (ClassNode node : ours.values()) {
            ClassNode copy = new ClassNode();
            String name = node.name;
            node.accept(new ClassRemapper(ASM9, copy, new SimpleRemapper(ASM9, renames)) { });
            if (renames.containsKey(name)) {
                errors.add(name + " was not converted");
            }
            renamed.put(copy.name, copy);
        }
        ours.clear();
        ours.putAll(renamed);

        int[] direct = {0};
        for (ClassNode node : ours.values()) {
            if (node.name.equals(TABLE)) {
                continue;
            }
            for (MethodNode method : node.methods) {
                for (AbstractInsnNode insn : method.instructions.toArray()) {
                    AbstractInsnNode replacement = allow(node, insn);
                    if (replacement != null) {
                        method.instructions.set(insn, replacement);
                        direct[0]++;
                    }
                }
            }
            checkOverrides(node);
        }
        save(out, ours, Map.of());
        System.out.println(hooks.size() + " hooks, " + accessors.size() + " accessors, " + direct[0] + " private accesses");
    }

    static String listed(ClassNode mixin) {
        return '"' + mixin.name.substring(MIXINS.length()) + '"';
    }

    static String target(ClassNode node) {
        AnnotationNode mixin = annotation(node.invisibleAnnotations, "Mixin");
        List<Type> types = value(mixin, "value", null);
        List<String> names = value(mixin, "targets", null);
        return types != null ? types.get(0).getInternalName() : names != null ? names.get(0).replace('.', '/') : null;
    }

    static AnnotationNode annotation(List<AnnotationNode> list, String simpleName) {
        if (list != null) {
            for (AnnotationNode a : list) {
                if (a.desc.endsWith("/" + simpleName + ";")) {
                    return a;
                }
            }
        }
        return null;
    }

    static AnnotationNode annotation(MethodNode m, String name) {
        AnnotationNode a = annotation(m.visibleAnnotations, name);
        return a != null ? a : annotation(m.invisibleAnnotations, name);
    }

    @SuppressWarnings("unchecked")
    static <T> T value(AnnotationNode a, String name, T otherwise) {
        if (a != null && a.values != null) {
            for (int i = 0; i < a.values.size(); i += 2) {
                if (a.values.get(i).equals(name)) {
                    return (T) a.values.get(i + 1);
                }
            }
        }
        return otherwise;
    }

    static String withSelf(String desc, String self) {
        return "(L" + self + ";" + desc.substring(1);
    }

    static FieldNode field(ClassNode node, String name) {
        return node.fields.stream().filter(f -> f.name.equals(name)).findFirst().orElse(null);
    }

    static MethodNode method(ClassNode node, String name, String desc) {
        return node.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(desc)).findFirst().orElse(null);
    }

    static ClassNode helper(ClassNode source) {
        ClassNode helper = new ClassNode();
        helper.visit(V21, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, source.name + "$H", null, "java/lang/Object", null);
        ours.remove(source.name);
        return helper;
    }

    static void accessor(ClassNode node, String target) {
        ClassNode helper = helper(node);
        for (MethodNode m : node.methods) {
            Type[] args = Type.getArgumentTypes(m.desc);
            Type result = Type.getReturnType(m.desc);
            MethodVisitor code = helper.visitMethod(ACC_PUBLIC | ACC_STATIC, m.name, withSelf(m.desc, node.name), null, null);
            code.visitCode();
            code.visitVarInsn(ALOAD, 0);
            int slot = 1;
            for (Type arg : args) {
                code.visitVarInsn(arg.getOpcode(ILOAD), slot);
                slot += arg.getSize();
            }
            AnnotationNode invoker = annotation(m, "Invoker");
            if (invoker != null) {
                String name = value(invoker, "value", "");
                if (method(game.get(target), name, m.desc) == null) {
                    errors.add(node.name + "." + m.name + ": no method " + target + "." + name + m.desc);
                }
                code.visitMethodInsn(INVOKEVIRTUAL, target, name, m.desc, false);
            } else {
                String name = value(annotation(m, "Accessor"), "value", "");
                String desc = args.length == 1 ? args[0].getDescriptor() : result.getDescriptor();
                FieldNode f = field(game.get(target), name);
                if (f == null || !f.desc.equals(desc)) {
                    errors.add(node.name + "." + m.name + ": no field " + target + "." + name + ":" + desc);
                }
                code.visitFieldInsn(args.length == 1 ? PUTFIELD : GETFIELD, target, name, desc);
            }
            code.visitInsn(result.getOpcode(IRETURN));
            code.visitMaxs(0, 0);
            code.visitEnd();
        }
        ours.put(helper.name, helper);
    }

    static void mixin(ClassNode node, String targetName, List<Hook> hooks) {
        ClassNode target = game.get(targetName);
        ClassNode helper = helper(node);
        Map<String, FieldNode> shared = new HashMap<>();
        for (FieldNode f : node.fields) {
            if (field(target, f.name) != null) {
                if (!field(target, f.name).desc.equals(f.desc)) {
                    errors.add(node.name + "." + f.name + ": game field has another type");
                }
            } else if (annotation(f.visibleAnnotations, "Shadow") != null) {
                errors.add(node.name + "." + f.name + ": no such game field");
            } else {
                shared.put(f.name, f);
                helper.fields.add(new FieldNode(ACC_PUBLIC | ACC_STATIC, f.name, f.desc, null, null));
            }
        }
        for (MethodNode m : node.methods) {
            boolean isStatic = (m.access & ACC_STATIC) != 0;
            if (m.name.equals("<init>")) {
                continue;
            }
            if (annotation(m, "Shadow") != null) {
                if (method(target, m.name, m.desc) == null) {
                    errors.add(node.name + "." + m.name + m.desc + ": no such game method");
                }
                continue;
            }
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof FieldInsnNode f && f.owner.equals(node.name)) {
                    if (!shared.containsKey(f.name)) {
                        f.owner = targetName;
                        continue;
                    }
                    f.owner = helper.name;
                    if (f.getOpcode() == GETFIELD) {
                        m.instructions.insertBefore(f, new InsnNode(POP));
                        f.setOpcode(GETSTATIC);
                    } else if (f.getOpcode() == PUTFIELD) {
                        m.instructions.insert(f, new InsnNode(POP));
                        f.setOpcode(PUTSTATIC);
                    }
                } else if (insn instanceof MethodInsnNode call && call.owner.equals(node.name)) {
                    MethodNode own = method(node, call.name, call.desc);
                    if (own == null || annotation(own, "Shadow") != null) {
                        call.owner = targetName;
                        continue;
                    }
                    call.owner = helper.name;
                    if (call.getOpcode() != INVOKESTATIC) {
                        call.desc = withSelf(call.desc, node.name);
                        call.setOpcode(INVOKESTATIC);
                    }
                } else if (insn instanceof InvokeDynamicInsnNode indy) {
                    for (int i = 0; i < indy.bsmArgs.length; i++) {
                        if (indy.bsmArgs[i] instanceof Handle h && h.getOwner().equals(node.name)) {
                            indy.bsmArgs[i] = new Handle(H_INVOKESTATIC, helper.name, h.getName(),
                                    h.getTag() == H_INVOKESTATIC ? h.getDesc() : withSelf(h.getDesc(), node.name), false);
                        }
                    }
                }
            }
            MethodNode copy = new MethodNode(ACC_PUBLIC | ACC_STATIC, m.name,
                    isStatic ? m.desc : withSelf(m.desc, node.name), null, null);
            m.accept(copy);
            copy.access = ACC_PUBLIC | ACC_STATIC;
            copy.visibleAnnotations = copy.invisibleAnnotations = null;
            helper.methods.add(copy);
            hook(node, target, helper, m, isStatic, hooks);
        }
        ours.put(helper.name, helper);
    }

    static MethodNode find(ClassNode node, ClassNode target, String spec) {
        int paren = spec.indexOf('(');
        String name = paren < 0 ? spec : spec.substring(0, paren);
        List<MethodNode> found = target.methods.stream().filter(m -> m.name.equals(name)
                && (m.access & (ACC_BRIDGE | ACC_ABSTRACT)) == 0 && (paren < 0 || m.desc.equals(spec.substring(paren)))).toList();
        if (found.size() != 1) {
            errors.add(node.name + ": " + found.size() + " methods match " + target.name + "." + spec);
            return null;
        }
        return found.get(0);
    }

    static void hook(ClassNode node, ClassNode target, ClassNode helper, MethodNode handler, boolean isStatic, List<Hook> hooks) {
        for (String type : List.of("Inject", "ModifyVariable", "ModifyArg", "ModifyExpressionValue", "Redirect", "SynchronizedOn", "WrapMethod", "Overwrite", "ModifyConstant", "ModifyReturnValue", "WrapOperation")) {
            AnnotationNode a = annotation(handler, type);
            if (a == null) {
                continue;
            }
            Object named = value(a, "method", null);
            for (String spec : named instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of(String.valueOf(named))) {
                MethodNode m = find(node, target, spec);
                if (m == null) {
                    continue;
                }
                boolean targetStatic = (m.access & ACC_STATIC) != 0;
                if (!type.equals("SynchronizedOn") && isStatic != targetStatic) {
                    errors.add(node.name + "." + handler.name + ": static does not match " + m.name);
                }
                Object atValue = value(a, "at", null);
                AnnotationNode at = atValue instanceof List<?> l ? (AnnotationNode) l.get(0) : (AnnotationNode) atValue;
                String where = value(at, "value", "");
                Handle call = where.equals("INVOKE") ? call(value(at, "target", "")) : null;
                int ordinal = value(at, "ordinal", -1);
                Handle game = new Handle(targetStatic ? H_INVOKESTATIC : H_INVOKEVIRTUAL, target.name, m.name, m.desc, false);
                String self = targetStatic ? null : node.name;
                Type[] args = Type.getArgumentTypes(m.desc);
                Type[] own = Type.getArgumentTypes(handler.desc);
                switch (type) {
                    case "Inject" -> inject(node, helper, handler, m, a, where, call, ordinal, game, self, hooks);
                    case "ModifyVariable" -> {
                        List<Integer> fits = new ArrayList<>();
                        for (int i = 0; i < args.length; i++) {
                            if (args[i].equals(own[0])) {
                                fits.add(i);
                            }
                        }
                        int index = value(a, "ordinal", -1);
                        if (!where.equals("HEAD") || (index < 0 && fits.size() != 1) || index >= fits.size()) {
                            errors.add(node.name + "." + handler.name + ": argument not found");
                            continue;
                        }
                        hooks.add(new Hook("HEAD_ARGUMENT", game, wrap(node, helper, handler, self, own, own[0], hooks.size()),
                                fits.get(Math.max(index, 0)), -1, null));
                    }
                    case "ModifyArg" -> hooks.add(new Hook("CALL_ARGUMENT", game,
                            wrap(node, helper, handler, self, own, own[0], hooks.size()), value(a, "index", 0), ordinal, call));
                    case "ModifyExpressionValue" -> hooks.add(new Hook("CALL_RESULT", game,
                            wrap(node, helper, handler, self, own, own[0], hooks.size()), 0, ordinal, call));
                    case "Redirect" -> hooks.add(new Hook("REPLACE_CALL", game,
                            new Handle(H_INVOKESTATIC, helper.name, handler.name, isStatic ? handler.desc : withSelf(handler.desc, node.name), false),
                            0, ordinal, call));
                    case "SynchronizedOn" -> hooks.add(new Hook("SYNCHRONIZED", game,
                            new Handle(H_INVOKESTATIC, helper.name, handler.name, handler.desc, false), 0, -1, null));
                    default -> errors.add(node.name + "." + handler.name + ": @" + type + " is not supported");
                }
            }
        }
    }

    static Handle call(String target) {
        int name = target.indexOf(';') + 1;
        int desc = target.indexOf('(');
        String owner = target.substring(1, name - 1);
        if (member(owner, target.substring(name, desc), target.substring(desc), false) == null) {
            errors.add("no such game method: " + target);
        }
        return new Handle(H_INVOKEVIRTUAL, owner, target.substring(name, desc), target.substring(desc), false);
    }

    static Handle wrap(ClassNode node, ClassNode helper, MethodNode handler, String self, Type[] args, Type value, int number) {
        if (args.length != 1) {
            errors.add(node.name + "." + handler.name + ": takes extra arguments");
        }
        String desc = "(" + (self == null ? "" : "L" + self + ";") + value + ")" + value;
        MethodVisitor code = helper.visitMethod(ACC_PUBLIC | ACC_STATIC, "hook" + number, desc, null, null);
        code.visitCode();
        code.visitFieldInsn(GETSTATIC, BOOT, "active", "Z");
        Label off = new Label();
        code.visitJumpInsn(IFEQ, off);
        if (self != null) {
            code.visitVarInsn(ALOAD, 0);
        }
        int slot = self == null ? 0 : 1;
        code.visitVarInsn(value.getOpcode(ILOAD), slot);
        code.visitMethodInsn(INVOKESTATIC, helper.name, handler.name, desc, false);
        code.visitInsn(value.getOpcode(IRETURN));
        code.visitLabel(off);
        frame(code, self, value);
        code.visitVarInsn(value.getOpcode(ILOAD), slot);
        code.visitInsn(value.getOpcode(IRETURN));
        code.visitMaxs(0, 0);
        code.visitEnd();
        return new Handle(H_INVOKESTATIC, helper.name, "hook" + number, desc, false);
    }

    static void frame(MethodVisitor code, String self, Type... types) {
        List<Object> locals = new ArrayList<>();
        if (self != null) {
            locals.add(self);
        }
        for (Type t : types) {
            locals.add(switch (t.getSort()) {
                case Type.LONG -> LONG;
                case Type.DOUBLE -> DOUBLE;
                case Type.FLOAT -> FLOAT;
                case Type.OBJECT, Type.ARRAY -> t.getInternalName();
                default -> INTEGER;
            });
        }
        code.visitFrame(F_NEW, locals.size(), locals.toArray(), 0, new Object[0]);
    }

    static void inject(ClassNode node, ClassNode helper, MethodNode handler, MethodNode m, AnnotationNode a, String where,
                       Handle call, int ordinal, Handle game, String self, List<Hook> hooks) {
        Type[] args = Type.getArgumentTypes(m.desc);
        Type[] own = Type.getArgumentTypes(handler.desc);
        Type result = Type.getReturnType(m.desc);
        boolean value = result.getSort() != Type.VOID;
        String info = value ? CIR : CI;
        String name = node.name + "." + handler.name;
        if (own.length == 0 || !own[own.length - 1].getInternalName().equals(info)) {
            errors.add(name + ": last argument must be " + info);
            return;
        }
        Type[] passed = Arrays.copyOf(own, own.length - 1);
        if (passed.length > 0 && !Arrays.equals(passed, args)) {
            errors.add(name + ": arguments differ from " + m.name + m.desc);
            return;
        }
        boolean atReturn = where.equals("RETURN") || where.equals("TAIL");
        boolean cancellable = value(a, "cancellable", false);
        String kind = switch (where) {
            case "HEAD" -> cancellable ? "HEAD_CANCEL" : "HEAD";
            case "RETURN", "TAIL" -> where;
            case "INVOKE" -> "BEFORE_CALL";
            default -> "?";
        };
        if (kind.equals("?") || (cancellable && where.equals("INVOKE"))) {
            errors.add(name + ": @At(" + where + ") is not supported here");
            return;
        }

        List<Type> takes = new ArrayList<>(Arrays.asList(passed));
        if (atReturn && value) {
            takes.add(result);
        }
        Type gives = atReturn ? result
                : !cancellable ? Type.VOID_TYPE
                : value ? Type.getType("[Ljava/lang/Object;") : Type.BOOLEAN_TYPE;
        StringBuilder desc = new StringBuilder("(").append(self == null ? "" : "L" + self + ";");
        takes.forEach(desc::append);
        desc.append(')').append(gives);

        MethodVisitor code = helper.visitMethod(ACC_PUBLIC | ACC_STATIC, "hook" + hooks.size(), desc.toString(), null, null);
        int first = self == null ? 0 : 1;
        int valueSlot = first;
        for (Type t : passed) {
            valueSlot += t.getSize();
        }
        int infoSlot = valueSlot + (atReturn && value ? result.getSize() : 0);
        code.visitCode();
        Label off = new Label();
        code.visitFieldInsn(GETSTATIC, BOOT, "active", "Z");
        code.visitJumpInsn(IFEQ, off);
        code.visitTypeInsn(NEW, info);
        code.visitInsn(DUP);
        code.visitLdcInsn(m.name);
        code.visitInsn(ICONST_1);
        if (atReturn && value) {
            code.visitVarInsn(result.getOpcode(ILOAD), valueSlot);
            box(code, result);
            code.visitMethodInsn(INVOKESPECIAL, info, "<init>", "(Ljava/lang/String;ZLjava/lang/Object;)V", false);
        } else {
            code.visitMethodInsn(INVOKESPECIAL, info, "<init>", "(Ljava/lang/String;Z)V", false);
        }
        code.visitVarInsn(ASTORE, infoSlot);
        if (self != null) {
            code.visitVarInsn(ALOAD, 0);
        }
        int slot = first;
        for (Type t : passed) {
            code.visitVarInsn(t.getOpcode(ILOAD), slot);
            slot += t.getSize();
        }
        code.visitVarInsn(ALOAD, infoSlot);
        code.visitMethodInsn(INVOKESTATIC, helper.name, handler.name,
                self == null ? handler.desc : withSelf(handler.desc, self), false);
        if (atReturn && value) {
            code.visitVarInsn(ALOAD, infoSlot);
            code.visitMethodInsn(INVOKEVIRTUAL, CIR, "getReturnValue", "()Ljava/lang/Object;", false);
            unbox(code, result);
            code.visitInsn(result.getOpcode(IRETURN));
        } else if (kind.equals("HEAD_CANCEL")) {
            code.visitVarInsn(ALOAD, infoSlot);
            code.visitMethodInsn(INVOKEVIRTUAL, CI, "isCancelled", "()Z", false);
            if (value) {
                code.visitJumpInsn(IFEQ, off);
                code.visitInsn(ICONST_1);
                code.visitTypeInsn(ANEWARRAY, "java/lang/Object");
                code.visitInsn(DUP);
                code.visitInsn(ICONST_0);
                code.visitVarInsn(ALOAD, infoSlot);
                code.visitMethodInsn(INVOKEVIRTUAL, CIR, "getReturnValue", "()Ljava/lang/Object;", false);
                code.visitInsn(AASTORE);
                code.visitInsn(ARETURN);
            } else {
                code.visitInsn(IRETURN);
            }
        } else {
            code.visitInsn(RETURN);
        }
        code.visitLabel(off);
        frame(code, self, takes.toArray(Type[]::new));
        if (atReturn && value) {
            code.visitVarInsn(result.getOpcode(ILOAD), valueSlot);
            code.visitInsn(result.getOpcode(IRETURN));
        } else if (kind.equals("HEAD_CANCEL")) {
            code.visitInsn(value ? ACONST_NULL : ICONST_0);
            code.visitInsn(value ? ARETURN : IRETURN);
        } else {
            code.visitInsn(RETURN);
        }
        code.visitMaxs(0, 0);
        code.visitEnd();
        hooks.add(new Hook(kind, game, new Handle(H_INVOKESTATIC, helper.name, "hook" + hooks.size(), desc.toString(), false),
                passed.length > 0 ? 1 : 0, ordinal, call));
    }

    static String boxOf(Type t) {
        return switch (t.getSort()) {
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
    }

    static void box(MethodVisitor code, Type t) {
        if (boxOf(t) != null) {
            code.visitMethodInsn(INVOKESTATIC, boxOf(t), "valueOf", "(" + t + ")L" + boxOf(t) + ";", false);
        }
    }

    static void unbox(MethodVisitor code, Type t) {
        code.visitTypeInsn(CHECKCAST, boxOf(t) != null ? boxOf(t) : t.getInternalName());
        if (boxOf(t) != null) {
            code.visitMethodInsn(INVOKEVIRTUAL, boxOf(t), t.getClassName() + "Value", "()" + t, false);
        }
    }


    static boolean isPublic(String name) {
        ClassNode node = game.get(name);
        if (node == null) {
            return true;
        }
        int access = node.access;
        for (var inner : node.innerClasses) {
            if (inner.name.equals(name)) {
                access = inner.access;
            }
        }
        return (access & ACC_PUBLIC) != 0 || (node.access & ACC_PUBLIC) != 0;
    }

    static boolean extendsGame(ClassNode from, String owner) {
        String name = from.superName;
        while (name != null) {
            if (name.equals(owner)) {
                return true;
            }
            ClassNode node = ours.containsKey(name) ? ours.get(name) : game.get(name);
            name = node == null ? null : node.superName;
        }
        return false;
    }

    static Object[] member(String owner, String name, String desc, boolean isField) {
        ClassNode node = ours.containsKey(owner) ? ours.get(owner) : game.get(owner);
        if (node == null) {
            return null;
        }
        if (isField) {
            FieldNode f = field(node, name);
            if (f != null && f.desc.equals(desc)) {
                return new Object[] {node.name, f.access};
            }
        } else {
            MethodNode m = method(node, name, desc);
            if (m != null) {
                return new Object[] {node.name, m.access};
            }
        }
        List<String> parents = new ArrayList<>(node.interfaces);
        if (node.superName != null) {
            parents.add(0, node.superName);
        }
        for (String parent : parents) {
            Object[] found = member(parent, name, desc, isField);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    static AbstractInsnNode allow(ClassNode from, AbstractInsnNode insn) {
        if (insn instanceof TypeInsnNode t && t.desc.charAt(0) != '[' && !isPublic(t.desc)) {
            errors.add(from.name + " uses non-public class " + t.desc);
        }
        if (insn instanceof LdcInsnNode l && l.cst instanceof Type t && t.getSort() == Type.OBJECT && !isPublic(t.getInternalName())) {
            errors.add(from.name + " uses non-public class " + t);
        }
        if (insn instanceof InvokeDynamicInsnNode indy) {
            for (Object arg : indy.bsmArgs) {
                if (arg instanceof Handle h && game.containsKey(h.getOwner())) {
                    Object[] found = member(h.getOwner(), h.getName(), h.getDesc(), false);
                    if (found == null || ((int) found[1] & ACC_PUBLIC) == 0 || !isPublic(h.getOwner())) {
                        errors.add(from.name + " refers to non-public " + h);
                    }
                }
            }
        }
        String owner;
        String name;
        String desc;
        boolean isField = insn instanceof FieldInsnNode;
        if (insn instanceof FieldInsnNode f) {
            owner = f.owner;
            name = f.name;
            desc = f.desc;
        } else if (insn instanceof MethodInsnNode m) {
            owner = m.owner;
            name = m.name;
            desc = m.desc;
        } else {
            return null;
        }
        Object[] found = member(owner, name, desc, isField);
        if (found == null) {
            return null;
        }
        if (!game.containsKey((String) found[0])) {
            return null;
        }
        int access = (int) found[1];
        boolean inherited = (access & ACC_PROTECTED) != 0 && extendsGame(from, (String) found[0])
                && (insn.getOpcode() == INVOKESPECIAL || (access & ACC_STATIC) != 0 || ours.containsKey(owner));
        boolean finalWrite = (access & ACC_FINAL) != 0 && (insn.getOpcode() == PUTFIELD || insn.getOpcode() == PUTSTATIC);
        if ((((access & ACC_PUBLIC) != 0 && (ours.containsKey(owner) || isPublic(owner))) || inherited) && !finalWrite) {
            return null;
        }
        if (name.equals("<init>")) {
            errors.add(from.name + " calls non-public constructor " + owner + desc);
            return null;
        }
        int tag = switch (insn.getOpcode()) {
            case GETFIELD -> H_GETFIELD;
            case GETSTATIC -> H_GETSTATIC;
            case PUTFIELD -> H_PUTFIELD;
            case PUTSTATIC -> H_PUTSTATIC;
            case INVOKESTATIC -> H_INVOKESTATIC;
            case INVOKEINTERFACE -> H_INVOKEINTERFACE;
            case INVOKEVIRTUAL -> H_INVOKEVIRTUAL;
            default -> 0;
        };
        if (tag == 0) {
            errors.add(from.name + ": cannot reach " + owner + "." + name);
            return null;
        }
        String self = "L" + (game.containsKey(owner) ? owner : (String) found[0]) + ";";
        String type = switch (insn.getOpcode()) {
            case GETFIELD -> "(" + self + ")" + desc;
            case GETSTATIC -> "()" + desc;
            case PUTFIELD -> "(" + self + desc + ")V";
            case PUTSTATIC -> "(" + desc + ")V";
            case INVOKESTATIC -> desc;
            default -> "(" + self + desc.substring(1);
        };
        return new InvokeDynamicInsnNode("a", visible(type), LINK,
                new Handle(tag, (String) found[0], name, desc, tag == H_INVOKEINTERFACE));
    }

    static String visible(String desc) {
        Type[] args = Type.getArgumentTypes(desc);
        Type result = Type.getReturnType(desc);
        for (int i = 0; i < args.length; i++) {
            args[i] = visible(args[i]);
        }
        return Type.getMethodDescriptor(visible(result), args);
    }

    static Type visible(Type t) {
        return t.getSort() == Type.OBJECT && !isPublic(t.getInternalName()) ? Type.getType(Object.class) : t;
    }

    static void checkOverrides(ClassNode node) {
        for (String parent = node.superName; parent != null; ) {
            ClassNode p = ours.containsKey(parent) ? ours.get(parent) : game.get(parent);
            if (p == null) {
                return;
            }
            if (game.containsKey(parent)) {
                if (!isPublic(parent) || (p.access & ACC_FINAL) != 0) {
                    errors.add(node.name + " cannot extend " + parent);
                }
                for (MethodNode m : node.methods) {
                    MethodNode over = m.name.startsWith("<") || (m.access & ACC_STATIC) != 0 ? null : method(p, m.name, m.desc);
                    if (over != null && ((over.access & ACC_FINAL) != 0 || (over.access & (ACC_PUBLIC | ACC_PROTECTED)) == 0)) {
                        errors.add(node.name + " cannot override " + parent + "." + m.name);
                    }
                }
            }
            parent = p.superName;
        }
    }


    static ClassNode table(List<Hook> hooks) {
        ClassNode node = new ClassNode();
        node.visit(V21, ACC_PUBLIC | ACC_SUPER, TABLE, null, "java/lang/Object", null);
        MethodVisitor code = node.visitMethod(ACC_STATIC, "hooks", "()V", null, null);
        code.visitCode();
        for (Hook h : hooks) {
            List<Object> args = new ArrayList<>(List.of(h.kind, h.target, h.handler, h.argument, h.ordinal));
            if (h.at != null) {
                args.add(h.at);
            }
            code.visitInvokeDynamicInsn("hook", "()V", LINK, args.toArray());
        }
        code.visitInsn(RETURN);
        code.visitMaxs(0, 0);
        code.visitEnd();
        return node;
    }

    static void finish(Path in, Path out) throws IOException {
        load(in, ours, 0);
        StringBuilder hooks = new StringBuilder();
        for (AbstractInsnNode insn : ours.remove(TABLE).methods.get(0).instructions) {
            if (insn instanceof InvokeDynamicInsnNode i) {
                Handle target = (Handle) i.bsmArgs[1];
                Handle handler = (Handle) i.bsmArgs[2];
                Handle at = i.bsmArgs.length > 5 ? (Handle) i.bsmArgs[5] : null;
                hooks.append(hooks.isEmpty() ? "" : "\n").append(String.join("\t", (String) i.bsmArgs[0],
                        target.getOwner(), target.getName(), target.getDesc(),
                        handler.getOwner(), handler.getName(), handler.getDesc(),
                        i.bsmArgs[3].toString(), i.bsmArgs[4].toString(),
                        at == null ? "" : at.getOwner(), at == null ? "" : at.getName(), at == null ? "" : at.getDesc()));
            }
        }
        for (ClassNode node : ours.values()) {
            for (MethodNode m : node.methods) {
                for (AbstractInsnNode insn : m.instructions) {
                    if (insn instanceof InvokeDynamicInsnNode i && i.bsm.getOwner().equals(LINK.getOwner())) {
                        Handle h = (Handle) i.bsmArgs[0];
                        i.bsmArgs = new Object[] {h.getTag(), h.getOwner(), h.getName(), h.getDesc()};
                    }
                }
            }
        }
        save(out, ours, Map.of("hooks.txt", hooks.toString().getBytes(StandardCharsets.UTF_8)));
    }
}

package com.eclipseware.imnotcheatingyouare.client.inject;

import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import java.io.PrintStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import sun.misc.Unsafe;

public final class OfflineCheck {
    static final String INJECT = "com.eclipseware.imnotcheatingyouare.client.inject.";
    static final PrintStream OUT = System.out;
    static Instrumentation jvm;
    static int bad;
    static byte[] last;

    public static void premain(String args, Instrumentation instrumentation) {
        jvm = instrumentation;
    }

    public static void main(String[] args) throws Exception {
        List<URL> jars = new ArrayList<>();
        for (String arg : Arrays.asList(args).subList(2, args.length)) {
            Path path = Path.of(arg);
            try (var files = Files.walk(path)) {
                for (Path p : files.filter(f -> f.toString().endsWith(".jar")).toList()) {
                    jars.add(p.toUri().toURL());
                }
            }
        }
        ClassLoader game = new URLClassLoader(jars.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
        Class<?> loaderClass = new URLClassLoader(new URL[] {Path.of(args[0]).toUri().toURL()}, game)
                .loadClass("com.eclipseware.imnotcheatingyouare.client.inject.MemoryLoader");
        ClassLoader loader = (ClassLoader) loaderClass.getMethod("open", ClassLoader.class, byte[].class, byte[].class)
                .invoke(null, game, Files.readAllBytes(Path.of(args[0])), Files.readAllBytes(Path.of(args[1])));
        Field files = loaderClass.getDeclaredField("files");
        files.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, byte[]> content = (Map<String, byte[]>) files.get(loader);

        links(loader, content);
        selfless(content);
        hooks(loader, game);
        String dll = System.getProperty("check.dll");
        if (dll != null) {
            nativeHooks(loader, game, dll);
        }
        OUT.println(bad == 0 ? "ALL OK" : bad + " PROBLEMS");
        if (System.getProperty("check.wait") != null) {
            OUT.println("READY " + ProcessHandle.current().pid());
            System.in.read();
        }
        Runtime.getRuntime().halt(bad == 0 ? 0 : 1);
    }

    static void fail(String what, Throwable t) {
        bad++;
        OUT.println("BAD " + what + (t == null ? "" : " " + t));
    }

    static void selfless(Map<String, byte[]> content) {
        int checked = 0;
        for (String line : new String(content.get("hooks.txt"), StandardCharsets.UTF_8).split("\n")) {
            String[] p = line.split("\t", -1);
            if (List.of("CALL_ARGUMENT", "CALL_RESULT", "REPLACE_CALL").contains(p[0])) {
                checked++;
                if (readsSelf(content, p[4], p[5], p[6])) {
                    fail(p[4] + "." + p[5] + " needs the hooked object, which moved calls do not have", null);
                }
            }
        }
        OUT.println(checked + " call hooks work without the hooked object");
    }

    static boolean readsSelf(Map<String, byte[]> content, String owner, String name, String desc) {
        ClassNode node = new ClassNode();
        new ClassReader(content.get(owner + ".class")).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        for (MethodNode method : node.methods) {
            if (!method.name.equals(name) || !method.desc.equals(desc)) {
                continue;
            }
            boolean loaded = false;
            for (AbstractInsnNode insn : method.instructions) {
                loaded |= insn instanceof VarInsnNode v && v.var == 0 && v.getOpcode() == Opcodes.ALOAD;
                if (loaded && insn instanceof MethodInsnNode m) {
                    return !m.owner.equals(owner) || m.getOpcode() != Opcodes.INVOKESTATIC
                            || readsSelf(content, m.owner, m.name, m.desc);
                }
            }
            return loaded;
        }
        return true;
    }

    static void links(ClassLoader loader, Map<String, byte[]> content) throws Exception {
        Class<?> access = loader.loadClass("com.eclipseware.imnotcheatingyouare.client.inject.Access");
        Method link = access.getMethods()[0];
        int classes = 0;
        int references = 0;
        int privates = 0;
        for (String file : new TreeSet<>(content.keySet())) {
            if (!file.endsWith(".class") || !(file.startsWith("com/eclipseware/") || file.startsWith("xyz/"))) {
                continue;
            }
            classes++;
            Class<?> type;
            try {
                type = Class.forName(file.substring(0, file.length() - 6).replace('/', '.'), false, loader);
                jvm.retransformClasses(type);
            } catch (Throwable t) {
                fail(file, t);
                continue;
            }
            ClassNode node = new ClassNode();
            new ClassReader(content.get(file)).accept(node, 0);
            for (MethodNode method : node.methods) {
                for (AbstractInsnNode insn : method.instructions) {
                    try {
                        if (insn instanceof MethodInsnNode m) {
                            references++;
                            reference(type.getClassLoader(), type, m.owner, m.name, m.desc, false, m.getOpcode() == Opcodes.INVOKESTATIC);
                        } else if (insn instanceof FieldInsnNode f) {
                            references++;
                            reference(type.getClassLoader(), type, f.owner, f.name, f.desc, true,
                                    f.getOpcode() == Opcodes.GETSTATIC || f.getOpcode() == Opcodes.PUTSTATIC);
                        } else if (insn instanceof TypeInsnNode t) {
                            Class.forName(Type.getObjectType(t.desc).getClassName(), false, type.getClassLoader());
                        } else if (insn instanceof InvokeDynamicInsnNode i) {
                            if (i.bsm.getName().equals("link")) {
                                privates++;
                                link.invoke(null, MethodHandles.lookup(), i.name, MethodType.fromMethodDescriptorString(i.desc, loader),
                                        i.bsmArgs[0], i.bsmArgs[1], i.bsmArgs[2], i.bsmArgs[3]);
                            }
                            for (Object arg : i.bsmArgs) {
                                if (arg instanceof Handle h) {
                                    reference(type.getClassLoader(), type, h.getOwner(), h.getName(), h.getDesc(), h.getTag() <= Opcodes.H_PUTSTATIC,
                                            h.getTag() == Opcodes.H_INVOKESTATIC || h.getTag() == Opcodes.H_GETSTATIC);
                                }
                            }
                        }
                    } catch (IllegalArgumentException | ClassNotFoundException ignored) {
                        if (insn instanceof TypeInsnNode t && !t.desc.startsWith("[")) {
                            fail(node.name + " uses " + t.desc, null);
                        } else if (insn instanceof InvokeDynamicInsnNode) {
                            fail(node.name, ignored);
                        }
                    } catch (Throwable t) {
                        fail(node.name + "." + method.name, t.getCause() != null ? t.getCause() : t);
                    }
                }
            }
        }
        OUT.println(classes + " classes, " + references + " references, " + privates + " private accesses checked");
    }

    static void reference(ClassLoader loader, Class<?> from, String owner, String name, String desc, boolean field, boolean isStatic)
            throws Exception {
        if (owner.startsWith("[") || owner.startsWith("java/lang/invoke/")) {
            return;
        }
        Class<?> type = Class.forName(owner.replace('/', '.'), false, loader);
        Member found = find(type, name, desc, field);
        if (found == null) {
            throw new NoSuchMethodException(owner + "." + name + desc);
        }
        int flags = found.getModifiers();
        if (Modifier.isStatic(flags) != isStatic && !name.equals("<init>")) {
            throw new IllegalAccessException("static mismatch: " + owner + "." + name);
        }
        Class<?> declaring = found.getDeclaringClass();
        boolean samePackage = declaring.getClassLoader() == from.getClassLoader()
                && declaring.getPackageName().equals(from.getPackageName());
        boolean allowed = Modifier.isPublic(flags) || declaring.getNestHost() == from.getNestHost()
                || (!Modifier.isPrivate(flags) && samePackage)
                || (Modifier.isProtected(flags) && declaring.isAssignableFrom(from));
        if (!allowed || (!Modifier.isPublic(type.getModifiers()) && type.getClassLoader() != from.getClassLoader()
                && !Modifier.isProtected(type.getModifiers()))) {
            throw new IllegalAccessException(owner + "." + name + desc);
        }
    }

    static Member find(Class<?> type, String name, String desc, boolean field) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            Member found = declared(c, name, desc, field);
            if (found != null) {
                return found;
            }
            for (Class<?> i : c.getInterfaces()) {
                found = find(i, name, desc, field);
                if (found != null) {
                    return found;
                }
            }
        }
        return type.isInterface() && !field ? declared(Object.class, name, desc, false) : null;
    }

    static Member declared(Class<?> c, String name, String desc, boolean field) {
        if (field) {
            return Arrays.stream(c.getDeclaredFields())
                    .filter(f -> f.getName().equals(name) && Type.getDescriptor(f.getType()).equals(desc)).findFirst().orElse(null);
        }
        if (name.equals("<init>")) {
            for (Constructor<?> k : c.getDeclaredConstructors()) {
                if (Type.getConstructorDescriptor(k).equals(desc)) {
                    return k;
                }
            }
            return null;
        }
        return Arrays.stream(c.getDeclaredMethods())
                .filter(m -> m.getName().equals(name) && Type.getMethodDescriptor(m).equals(desc)).findFirst().orElse(null);
    }

    static Object call(Class<?> c, String name, Object... args) throws Exception {
        for (Method m : c.getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                return m.invoke(null, args);
            }
        }
        throw new NoSuchMethodException(name);
    }

    static void hooks(ClassLoader loader, ClassLoader game) throws Exception {
        Class<?> hooks = loader.loadClass("com.eclipseware.imnotcheatingyouare.client.inject.Hooks");
        Class<?>[] targets = (Class<?>[]) call(hooks, "prepare");
        Method transform = hooks.getDeclaredMethod("transform", String.class, byte[].class);
        transform.setAccessible(true);
        ClassFileTransformer transformer = new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader l, String name, Class<?> c, ProtectionDomain d, byte[] body) {
                try {
                    return c == null ? null : (last = (byte[]) transform.invoke(null, name, body));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        jvm.addTransformer(transformer, true);
        int hooked = 0;
        for (Class<?> target : targets) {
            try {
                jvm.retransformClasses(target);
                hooked++;
            } catch (Throwable t) {
                fail("hooking " + target.getName(), t instanceof VerifyError ? explain(target, game) : t);
            }
        }
        Field problems = hooks.getDeclaredField("PROBLEMS");
        problems.setAccessible(true);
        ((List<?>) problems.get(null)).forEach(p -> fail(p.toString(), null));
        OUT.println(hooked + " of " + targets.length + " game classes hooked");

        for (String start : System.getProperty("check.bootstrap").split(",")) {
            String[] name = start.split("/");
            game.loadClass(name[0]).getMethod(name[1]).invoke(null);
        }

        behaviour(loader, game, () -> {
            jvm.removeTransformer(transformer);
            jvm.retransformClasses(targets);
        });
    }

    interface Restore {
        void run() throws Exception;
    }

    static void behaviour(ClassLoader loader, ClassLoader game, Restore restore) throws Exception {
        Class<?> hooks = loader.loadClass(INJECT + "Hooks");
        Class<?> boot = loader.loadClass(INJECT + "Boot");
        Class<?> xray = loader.loadClass("com.eclipseware.imnotcheatingyouare.client.module.impl.Xray");
        Class<?> module = loader.loadClass("com.eclipseware.imnotcheatingyouare.client.module.Module");
        String[] graph = null;
        for (Object hook : (List<?>) call(hooks, "read")) {
            String[] parts = new String[4];
            int i = 0;
            for (String name : new String[] {"holder", "owner", "method", "desc"}) {
                Method getter = hook.getClass().getDeclaredMethod(name);
                getter.setAccessible(true);
                parts[i++] = (String) getter.invoke(hook);
            }
            if (parts[0].endsWith("VisGraphMixin$H")) {
                graph = parts;
            }
        }
        Class<?> visGraph = game.loadClass(graph[1].replace('/', '.'));
        MethodType type = MethodType.fromMethodDescriptorString(graph[3], game);
        Method setOpaque = visGraph.getMethod(graph[2], type.parameterArray());
        Class<?> positionType = type.parameterType(0);
        Object position = positionType.getConstructor(int.class, int.class, int.class).newInstance(1, 2, 3);
        Field unsafe = Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        Object on = ((Unsafe) unsafe.get(null)).allocateInstance(xray);
        xray.getField("INSTANCE").set(null, on);
        Method toggle = module.getMethod("setToggled", boolean.class);
        toggle.invoke(on, true);

        Field active = boot.getField("active");
        expect("hook ignored while inactive", opaque(visGraph, setOpaque, position), true);
        active.set(null, true);
        expect("hook cancels the game method", opaque(visGraph, setOpaque, position), false);
        toggle.invoke(on, false);
        expect("game method runs with the module off", opaque(visGraph, setOpaque, position), true);
        toggle.invoke(on, true);
        restore.run();
        call(hooks, "forget");
        expect("original code after restoring", opaque(visGraph, setOpaque, position), true);
        active.set(null, false);
    }

    static int startDll(String file) {
        NativeLibrary kernel = NativeLibrary.getInstance("kernel32");
        Pointer dll = kernel.getFunction("LoadLibraryW").invokePointer(new Object[] {new WString(file)});
        Pointer start = kernel.getFunction("GetProcAddress").invokePointer(new Object[] {dll, "MarlowStart"});
        Object[] arguments = {null, 0L, start, null, 0, null};
        Pointer thread = kernel.getFunction("CreateThread").invokePointer(arguments);
        kernel.getFunction("WaitForSingleObject").invokeInt(new Object[] {thread, 60_000});
        IntByReference code = new IntByReference(-1);
        kernel.getFunction("GetExitCodeThread").invokeInt(new Object[] {thread, code});
        return code.getValue();
    }

    static void nativeHooks(ClassLoader loader, ClassLoader game, String file) throws Exception {
        game.loadClass("net.minecraft.client.main.Main");
        int code = startDll(file);
        expect("DLL loads the client and finds no running game (code " + code + ")", code == 7, true);
        Class<?> boot = null;
        for (Class<?> c : jvm.getAllLoadedClasses()) {
            if (c.getName().equals(INJECT + "Boot") && c.getClassLoader() != loader) {
                boot = c;
            }
        }
        if (boot == null) {
            fail("the DLL did not load the client", null);
            return;
        }
        ClassLoader injected = boot.getClassLoader();
        Class<?> loaderClass = injected.loadClass(INJECT + "MemoryLoader");
        expect("one loader class", loaderClass == injected.getClass(), true);
        Class<?> packClass = injected.loadClass(INJECT + "ClientPack");
        Map<?, ?> packFiles = (Map<?, ?>) call(packClass, "files");
        expect("client pack reads its " + packFiles.size() + " files", packFiles.size() > 400, true);
        Class<?>[] targets = (Class<?>[]) call(injected.loadClass(INJECT + "Hooks"), "prepare");
        Class<?> natives = injected.loadClass(INJECT + "Natives");
        Object result = call(natives, "retransform", targets, true);
        expect("DLL hooks " + targets.length + " classes (JVMTI " + result + ")", result.equals(0), true);
        behaviour(injected, game, () -> {
            Object restored = call(natives, "retransform", targets, false);
            expect("DLL restores them (JVMTI " + restored + ")", restored.equals(0), true);
        });
    }

    static Throwable explain(Class<?> target, ClassLoader game) {
        byte[] body = last;
        try {
            Class.forName(target.getName(), true, new ClassLoader(game) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    Class<?> known = findLoadedClass(name);
                    return known != null ? known : name.equals(target.getName())
                            ? defineClass(name, body, 0, body.length) : super.loadClass(name, resolve);
                }
            });
            return new VerifyError("no reason found");
        } catch (Throwable t) {
            return t;
        }
    }

    static boolean opaque(Class<?> graph, Method set, Object position) throws Exception {
        Object g = graph.getConstructor().newInstance();
        set.invoke(g, position);
        for (Field f : graph.getDeclaredFields()) {
            if (f.getType() == java.util.BitSet.class) {
                f.setAccessible(true);
                return !((java.util.BitSet) f.get(g)).isEmpty();
            }
        }
        throw new IllegalStateException("no BitSet");
    }

    static void expect(String what, boolean actual, boolean wanted) {
        OUT.println((actual == wanted ? "ok  " : "BAD ") + what);
        bad += actual == wanted ? 0 : 1;
    }
}

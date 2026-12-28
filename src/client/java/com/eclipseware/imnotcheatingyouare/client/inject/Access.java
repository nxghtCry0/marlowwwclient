package com.eclipseware.imnotcheatingyouare.client.inject;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import org.objectweb.asm.Opcodes;

public final class Access {
    private Access() {
    }

    public static CallSite link(MethodHandles.Lookup caller, String ignored, MethodType type,
                                int kind, String owner, String name, String desc) throws Throwable {
        ClassLoader loader = Access.class.getClassLoader();
        Class<?> start = Class.forName(owner.replace('/', '.'), false, loader);
        MethodHandle handle;
        if (kind <= Opcodes.H_PUTSTATIC) {
            Field field = findField(start, name, desc);
            field.setAccessible(true);
            boolean read = kind == Opcodes.H_GETFIELD || kind == Opcodes.H_GETSTATIC;
            handle = read ? MethodHandles.lookup().unreflectGetter(field) : MethodHandles.lookup().unreflectSetter(field);
        } else {
            handle = findMethod(start, name, MethodType.fromMethodDescriptorString(desc, loader),
                    kind == Opcodes.H_INVOKESTATIC);
        }
        return new ConstantCallSite(handle.asFixedArity().asType(type));
    }

    private static Field findField(Class<?> start, String name, String desc) throws NoSuchFieldException {
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (field.getName().equals(name) && field.getType().descriptorString().equals(desc)) {
                    return field;
                }
            }
        }
        throw new NoSuchFieldException(start.getName() + "." + name + ":" + desc);
    }

    private static MethodHandle findMethod(Class<?> start, String name, MethodType type, boolean isStatic)
            throws ReflectiveOperationException {
        ReflectiveOperationException error = null;
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(c, MethodHandles.lookup());
            try {
                return isStatic ? lookup.findStatic(c, name, type) : lookup.findVirtual(c, name, type);
            } catch (NoSuchMethodException | IllegalAccessException e) {
                error = error == null ? e : error;
            }
        }
        throw error;
    }
}

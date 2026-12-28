package com.eclipseware.imnotcheatingyouare.client.inject;

import com.eclipseware.imnotcheatingyouare.client.ImnotcheatingyouareClient;
import com.eclipseware.imnotcheatingyouare.client.glassui.bridge.ClientNotificationService;
import com.eclipseware.imnotcheatingyouare.client.glassui.render.StreamproofOverlay;
import com.eclipseware.imnotcheatingyouare.client.module.Module;
import com.eclipseware.imnotcheatingyouare.client.module.impl.KeybindList;
import com.eclipseware.imnotcheatingyouare.client.setting.ConfigManager;
import com.sun.jna.Function;
import com.sun.jna.Pointer;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import xyz.breadloaf.imguimc.imgui.ImguiLoader;

public final class Boot {
    private static final int OK = 0;
    private static final int NOT_READY = 7;
    private static final int QUEUED = 8;
    private static final int MOD_INSTALLED = 11;

    private static final String IMGUI_PATH = "imgui.library.path";

    public static volatile boolean active;

    private static Class<?>[] hooked = new Class<?>[0];
    private static long dllHandle;
    private static Path dllFile;
    private static Path nativeFolder;
    private static boolean unloading;

    private Boot() {
    }

    static int start(long handle, String file) throws Throwable {
        dllHandle = handle;
        dllFile = Path.of(file);
        ClassLoader game = Boot.class.getClassLoader().getParent();
        if (game.getResource("com/eclipseware/imnotcheatingyouare/client/ImnotcheatingyouareClient.class") != null) {
            return MOD_INSTALLED;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null || mc.getOverlay() != null) {
            return NOT_READY;
        }
        CompletableFuture<Void> done = new CompletableFuture<>();
        mc.execute(() -> {
            try {
                install(mc);
                done.complete(null);
            } catch (Throwable t) {
                unload(mc);
                done.completeExceptionally(t);
            }
        });
        try {
            done.get(30, TimeUnit.SECONDS);
            return OK;
        } catch (TimeoutException e) {
            return QUEUED;
        } catch (ExecutionException e) {
            throw e.getCause();
        }
    }

    private static void install(Minecraft mc) throws Exception {
        loadImGui();
        new ImnotcheatingyouareClient().onInitializeClient();
        hooked = Hooks.prepare();
        active = true;
        int error = Natives.retransform(hooked, true);
        if (error != 0) {
            for (Class<?> c : hooked) {
                int code = Natives.retransform(new Class<?>[] {c}, true);
                if (code != 0) {
                    Hooks.PROBLEMS.add(c.getName() + " was rejected (JVMTI error " + code + ")");
                }
            }
        }
        Hooks.PROBLEMS.forEach(problem -> System.err.println("[Marlow] Hook not placed: " + problem));

        mc.reloadResourcePacks().thenRunAsync(() -> {
            if (!active) {
                return;
            }
            if (mc.screen instanceof TitleScreen) {
                mc.setScreen(mc.screen);
            }
            int missing = Hooks.PROBLEMS.size();
            SystemToast.add(mc.getToastManager(), new SystemToast.SystemToastId(), Component.literal("Marlow Client loaded"),
                    Component.literal(missing == 0 ? "Press Right Shift to open" : missing + " hooks failed, see the game log"));
        }, mc);
    }

    private static void loadImGui() throws IOException {
        nativeFolder = Files.createTempDirectory("marlow-");
        try (InputStream dll = Boot.class.getResourceAsStream("/io/imgui/java/native-bin/imgui-java64.dll")) {
            Files.copy(dll, nativeFolder.resolve("imgui-java64.dll"));
        }
        String before = System.setProperty(IMGUI_PATH, nativeFolder.toString());
        try {
            imgui.ImGui.init();
        } catch (UnsatisfiedLinkError e) {
            e.printStackTrace();
        } finally {
            if (before == null) {
                System.clearProperty(IMGUI_PATH);
            } else {
                System.setProperty(IMGUI_PATH, before);
            }
        }
    }

    public static boolean injected() {
        return Boot.class.getClassLoader() instanceof MemoryLoader;
    }

    public static void requestUnload() {
        Minecraft mc = Minecraft.getInstance();
        mc.schedule(() -> unload(mc));
    }

    private static void unload(Minecraft mc) {
        if (unloading) {
            return;
        }
        unloading = true;
        ImnotcheatingyouareClient client = ImnotcheatingyouareClient.INSTANCE;
        if (client != null && client.moduleManager != null && active) {
            attempt(ConfigManager::save);
            closeOwnScreen(mc);
            ClientNotificationService.setSuppressModuleHook(true);
            for (Module module : client.moduleManager.modules) {
                if (module.isToggled()) {
                    attempt(() -> switchOff(module));
                }
            }
            attempt(() -> ClientEvents.fire(ClientEvents.START_TICK, mc));
            attempt(() -> ClientEvents.fire(ClientEvents.END_TICK, mc));
        }
        attempt(StreamproofOverlay::hide);
        active = false;
        if (hooked.length > 0) {
            Natives.retransform(hooked, false);
        }
        if (client != null) {
            if (client.saveHook != null) {
                Runtime.getRuntime().removeShutdownHook(client.saveHook);
            }
            if (client.moduleManager != null) {
                client.moduleManager.modules.forEach(Boot::stopThreads);
            }
        }
        attempt(ImguiLoader::shutdown);
        closeOwnScreen(mc);

        Thread cleanup = new Thread(Boot::cleanUp, "Cleanup");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    static void switchOff(Module module) {
        if (module instanceof KeybindList list) {
            list.setConfirmedDisable(true);
        }
        module.toggle();
    }

    private static void closeOwnScreen(Minecraft mc) {
        if (mc.screen != null && mc.screen.getClass().getClassLoader() == Boot.class.getClassLoader()) {
            attempt(() -> mc.setScreen(null));
        }
    }

    private static void attempt(Runnable step) {
        try {
            step.run();
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    private static void stopThreads(Module module) {
        for (Field field : module.getClass().getDeclaredFields()) {
            if (ExecutorService.class.isAssignableFrom(field.getType())) {
                try {
                    field.setAccessible(true);
                    if (field.get(module) instanceof ExecutorService pool) {
                        pool.shutdownNow();
                    }
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    private static void cleanUp() {
        try {
            Thread.sleep(10_000);
        } catch (InterruptedException e) {
            return;
        }
        Hooks.forget();
        ImnotcheatingyouareClient.INSTANCE = null;
        ((MemoryLoader) Boot.class.getClassLoader()).files().keySet().removeIf(name -> name.startsWith("assets/"));
        Function.getFunction("kernel32", "FreeLibrary").invokeInt(new Object[] {new Pointer(dllHandle)});
        try {
            Files.deleteIfExists(dllFile);
        } catch (IOException e) {
            dllFile.toFile().deleteOnExit();
        }
    }
}

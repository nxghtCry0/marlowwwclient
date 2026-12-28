package com.eclipseware.imnotcheatingyouare.client.inject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;

public final class ClientEvents {
    public static final List<Consumer<Minecraft>> START_TICK = new ArrayList<>();
    public static final List<Consumer<Minecraft>> END_TICK = new ArrayList<>();

    private ClientEvents() {
    }

    public static void fire(List<Consumer<Minecraft>> listeners, Minecraft mc) {
        for (Consumer<Minecraft> listener : listeners) {
            listener.accept(mc);
        }
    }
}

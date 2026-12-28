package com.eclipseware.imnotcheatingyouare.client.inject;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

public final class LocalCommands {
    public static final CommandDispatcher<Source> DISPATCHER = new CommandDispatcher<>();

    private LocalCommands() {
    }

    public static final class Source {
        public void sendFeedback(Component message) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(message, false);
            }
        }
    }

    public static LiteralArgumentBuilder<Source> literal(String name) {
        return LiteralArgumentBuilder.literal(name);
    }

    public static <T> RequiredArgumentBuilder<Source, T> argument(String name, ArgumentType<T> type) {
        return RequiredArgumentBuilder.argument(name, type);
    }

    public static boolean run(String chatLine) {
        if (!chatLine.startsWith("/")) {
            return false;
        }
        String command = chatLine.substring(1).trim();
        if (DISPATCHER.getRoot().getChild(command.split(" ", 2)[0]) == null) {
            return false;
        }
        Minecraft.getInstance().schedule(() -> {
            Source source = new Source();
            try {
                DISPATCHER.execute(command, source);
            } catch (CommandSyntaxException e) {
                source.sendFeedback(Component.literal("\u00a7d[Marlow] \u00a7c" + e.getMessage()));
            }
        });
        return true;
    }
}

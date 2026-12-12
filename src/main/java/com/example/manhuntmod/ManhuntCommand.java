package com.example.manhuntmod;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import java.util.*;

public class ManhuntCommand {
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("startgame")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.argument("args", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            String raw = StringArgumentType.getString(ctx, "args").trim();
                            String[] parts = raw.split("\\s+");
                            if (parts.length < 4) {
                                ctx.getSource().sendFailure(Component.literal("Формат: /startgame <ники выживших...> <старт> <кд_компаса> <штраф_смерти>"));
                                return 0;
                            }

                            long startDelayTicks = parseTime(parts[parts.length - 3]);
                            long compassCdTicks = parseTime(parts[parts.length - 2]);
                            long deathFreezeTicks = parseTime(parts[parts.length - 1]);

                            if (startDelayTicks < 0 || compassCdTicks < 0 || deathFreezeTicks < 0) {
                                ctx.getSource().sendFailure(Component.literal("Неверный формат времени! Используйте например: 120s 600s 45s"));
                                return 0;
                            }

                            MinecraftServer server = ctx.getSource().getServer();
                            List<ServerPlayer> runners = new ArrayList<>();
                            for (int i = 0; i < parts.length - 3; i++) {
                                ServerPlayer p = server.getPlayerList().getPlayerByName(parts[i]);
                                if (p == null) {
                                    ctx.getSource().sendFailure(Component.literal("Игрок не найден в сети: " + parts[i]));
                                    return 0;
                                }
                                if (!runners.contains(p)) runners.add(p);
                            }

                            ManhuntManager.startGame(server, runners, startDelayTicks, compassCdTicks, deathFreezeTicks);
                            return 1;
                        })));

        dispatcher.register(Commands.literal("stopgame")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .executes(ctx -> {
                    ManhuntManager.stopGame(ctx.getSource().getServer(), "§c[Manhunt] Игра остановлена администратором.");
                    return 1;
                }));
    }

    private static long parseTime(String str) {
        try {
            String lower = str.toLowerCase(Locale.ROOT);
            if (lower.endsWith("s")) return Long.parseLong(lower.substring(0, lower.length() - 1)) * 20L;
            if (lower.endsWith("t")) return Long.parseLong(lower.substring(0, lower.length() - 1));
            return Long.parseLong(lower) * 20L;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}

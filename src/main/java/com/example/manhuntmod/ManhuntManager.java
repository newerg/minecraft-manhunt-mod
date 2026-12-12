package com.example.manhuntmod;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import java.util.*;

public class ManhuntManager {
    private static final ResourceLocation FREEZE_MOD_ID = ResourceLocation.fromNamespaceAndPath("manhuntmod", "freeze_lock");

    private record FrozenAnchor(ServerLevel level, double x, double y, double z, float yaw, float pitch, long ticksLeft, boolean isDeathPenalty) {}

    private static boolean active = false;
    private static long compassCooldownTicks = 12000;
    private static long deathPenaltyTicks = 900;

    private static final Set<UUID> aliveRunners = new HashSet<>();
    private static final Set<UUID> allRunners = new HashSet<>();
    private static final Set<UUID> hunters = new HashSet<>();
    private static final Map<UUID, FrozenAnchor> frozenHunters = new HashMap<>();

    private static Component stopBtn() {
        return Component.literal(" [СТОП]").withStyle(s -> s.withColor(ChatFormatting.RED).withBold(true)
                .withClickEvent(new ClickEvent.RunCommand("/stopgame"))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal("Остановить игру"))));
    }

    public static void startGame(MinecraftServer server, List<ServerPlayer> runners, long startDelay, long compassCd, long deathPenalty) {
        stopGame(server, null);
        active = true;
        compassCooldownTicks = compassCd;
        deathPenaltyTicks = deathPenalty;

        for (ServerPlayer r : runners) {
            aliveRunners.add(r.getUUID());
            allRunners.add(r.getUUID());
            r.setGameMode(GameType.SURVIVAL);
            r.setHealth(r.getMaxHealth());
            r.getFoodData().setFoodLevel(20);
            r.removeAllEffects();
        }

        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!allRunners.contains(p.getUUID())) {
                hunters.add(p.getUUID());
                p.setGameMode(GameType.SURVIVAL);
                p.setHealth(p.getMaxHealth());
                p.getFoodData().setFoodLevel(20);
                p.removeAllEffects();
                giveTrackerCompass(p, server);
                if (startDelay > 0) {
                    freezePlayer(p, startDelay, false);
                }
            }
        }

        Component msg = Component.literal("§a[Manhunt] Игра началась! Выживших: " + runners.size() + ", Охотников: " + hunters.size()).append(stopBtn());
        server.getPlayerList().broadcastSystemMessage(msg, false);
    }

    public static void stopGame(MinecraftServer server, String reason) {
        if (server != null) {
            for (UUID id : new ArrayList<>(frozenHunters.keySet())) {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p != null) unfreezePlayer(p, false);
            }
        }
        active = false;
        aliveRunners.clear();
        allRunners.clear();
        hunters.clear();
        frozenHunters.clear();
        if (server != null && reason != null) {
            server.getPlayerList().broadcastSystemMessage(Component.literal(reason), false);
        }
    }

    private static void freezePlayer(ServerPlayer p, long ticks, boolean isDeathPenalty) {
        if (isDeathPenalty) {
            p.setGameMode(GameType.SPECTATOR);
        } else {
            p.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, (int) ticks + 20, 1, false, false));
            p.addEffect(new MobEffectInstance(MobEffects.DARKNESS, (int) ticks + 20, 1, false, false));
        }

        AttributeInstance speed = p.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null && !speed.hasModifier(FREEZE_MOD_ID)) {
            speed.addTransientModifier(new AttributeModifier(FREEZE_MOD_ID, -1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        }
        AttributeInstance jump = p.getAttribute(Attributes.JUMP_STRENGTH);
        if (jump != null && !jump.hasModifier(FREEZE_MOD_ID)) {
            jump.addTransientModifier(new AttributeModifier(FREEZE_MOD_ID, -1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        }

        frozenHunters.put(p.getUUID(), new FrozenAnchor((ServerLevel) p.level(), p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot(), ticks, isDeathPenalty));
    }

    private static void unfreezePlayer(ServerPlayer p, boolean restoreSurvival) {
        frozenHunters.remove(p.getUUID());
        p.removeEffect(MobEffects.BLINDNESS);
        p.removeEffect(MobEffects.DARKNESS);

        AttributeInstance speed = p.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null) speed.removeModifier(FREEZE_MOD_ID);
        AttributeInstance jump = p.getAttribute(Attributes.JUMP_STRENGTH);
        if (jump != null) jump.removeModifier(FREEZE_MOD_ID);

        if (restoreSurvival) {
            p.setGameMode(GameType.SURVIVAL);
            p.sendSystemMessage(Component.literal("§a[Manhunt] Вы снова в игре!"));
            ((ServerLevel) p.level()).playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 1.0f, 1.0f);
        }
    }

    public static void giveTrackerCompass(ServerPlayer hunter, MinecraftServer server) {
        for (int i = 0; i < hunter.getInventory().getContainerSize(); i++) {
            if (isTrackerCompass(hunter.getInventory().getItem(i))) return;
        }
        ItemStack compass = new ItemStack(Items.COMPASS);
        compass.set(DataComponents.CUSTOM_NAME, Component.literal("§6§lКомпас Охотника"));
        var enchantRegistry = server.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        enchantRegistry.get(Enchantments.VANISHING_CURSE).ifPresent(ench -> compass.enchant(ench, 1));
        hunter.getInventory().add(compass);
    }

    private static boolean isTrackerCompass(ItemStack stack) {
        if (!stack.is(Items.COMPASS)) return false;
        Component name = stack.get(DataComponents.CUSTOM_NAME);
        return name != null && name.getString().contains("Компас Охотника");
    }

    public static InteractionResult onCompassUse(ServerPlayer hunter, InteractionHand hand) {
        if (!active || !hunters.contains(hunter.getUUID())) return InteractionResult.PASS;
        ItemStack stack = hunter.getItemInHand(hand);
        if (!isTrackerCompass(stack)) return InteractionResult.PASS;

        if (frozenHunters.containsKey(hunter.getUUID())) {
            hunter.sendSystemMessage(Component.literal("§cВы сейчас заморожены и не можете использовать компас!"));
            return InteractionResult.FAIL;
        }

        if (hunter.getCooldowns().isOnCooldown(stack)) {
            return InteractionResult.FAIL;
        }

        MinecraftServer server = ((ServerLevel) hunter.level()).getServer();
        ServerPlayer nearest = null;
        double bestDistSq = Double.MAX_VALUE;

        for (UUID runnerId : aliveRunners) {
            ServerPlayer r = server.getPlayerList().getPlayer(runnerId);
            if (r != null && r.isAlive()) {
                // Подсветка (Свечение) на 10 секунд (200 тиков) ВСЕМ выжившим
                r.addEffect(new MobEffectInstance(MobEffects.GLOWING, 200, 0, false, false));
                if (r.level() == hunter.level()) {
                    double d = r.distanceToSqr(hunter);
                    if (d < bestDistSq) {
                        bestDistSq = d;
                        nearest = r;
                    }
                }
            }
        }

        if (nearest != null) {
            GlobalPos targetPos = GlobalPos.of(nearest.level().dimension(), nearest.blockPosition());
            stack.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(Optional.of(targetPos), false));
            int dist = (int) Math.sqrt(bestDistSq);
            hunter.sendSystemMessage(Component.literal("§e[Компас] Ближайший выживший: §l" + nearest.getName().getString() + " §r§e(" + dist + " м). Все выжившие подсвечены на 10 сек!"));
        } else {
            hunter.sendSystemMessage(Component.literal("§e[Компас] Выжившие в другом измерении, но все они подсвечены на 10 сек!"));
        }

        ((ServerLevel) hunter.level()).playSound(null, hunter.getX(), hunter.getY(), hunter.getZ(), SoundEvents.ENDER_EYE_DEATH, SoundSource.PLAYERS, 1.0f, 1.0f);
        hunter.getCooldowns().addCooldown(stack, (int) compassCooldownTicks);
        return InteractionResult.SUCCESS;
    }

    public static void onPlayerDeath(ServerPlayer player) {
        if (!active) return;
        UUID id = player.getUUID();
        MinecraftServer server = ((ServerLevel) player.level()).getServer();
if (aliveRunners.remove(id)) {
player.setGameMode(GameType.SPECTATOR);
server.getPlayerList().broadcastSystemMessage(
Component.literal("§c[Manhunt] Выживший §l" + player.getName().getString() + "§r§c выбыл! Осталось выживших: " + aliveRunners.size()), false);
if (aliveRunners.isEmpty()) {
stopGame(server, "§6§l[Manhunt] Все выжившие погибли! ПОБЕДА ОХОТНИКОВ!");
}
}
}
public static void onPlayerRespawn(ServerPlayer newPlayer) {
if (!active) return;
if (hunters.contains(newPlayer.getUUID())) {
MinecraftServer server = ((ServerLevel) newPlayer.level()).getServer();
giveTrackerCompass(newPlayer, server);
if (deathPenaltyTicks > 0) {
freezePlayer(newPlayer, deathPenaltyTicks, true);
newPlayer.sendSystemMessage(Component.literal("§c[Manhunt] Вы погибли! Ожидание возрождения: " + (deathPenaltyTicks / 20.0) + " сек."));
}
}
}
public static void tick(MinecraftServer server) {
if (!active) return;
// Проверка на случай, если выживший вышел с сервера или погиб
aliveRunners.removeIf(id -> {
ServerPlayer r = server.getPlayerList().getPlayer(id);
return r == null || !r.isAlive();
});
if (aliveRunners.isEmpty()) {
stopGame(server, "§6§l[Manhunt] Выживших больше не осталось! ПОБЕДА ОХОТНИКОВ!");
return;
}
// Обработка замороженных охотников (на старте и после смерти)
Iterator<Map.Entry<UUID, FrozenAnchor>> it = frozenHunters.entrySet().iterator();
while (it.hasNext()) {
Map.Entry<UUID, FrozenAnchor> entry = it.next();
ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
if (p == null) {
it.remove();
continue;
}
FrozenAnchor anchor = entry.getValue();
if (anchor.isDeathPenalty() && p.gameMode.getGameModeForPlayer() != GameType.SPECTATOR) {
p.setGameMode(GameType.SPECTATOR);
}
// Жёстко удерживаем на месте (не даём двигаться)
p.teleportTo(anchor.level(), anchor.x(), anchor.y(), anchor.z(), Set.of(), anchor.yaw(), anchor.pitch(), false);
p.setDeltaMovement(0, 0, 0);
long nextTicks = anchor.ticksLeft() - 1;
if (nextTicks % 20 == 0 && nextTicks > 0) {
long sec = nextTicks / 20;
String label = anchor.isDeathPenalty() ? "§cВозрождение через: §l" + sec + " сек." : "§eОхота начнётся через: §l" + sec + " сек.";
p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(label)));
p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal("§7Ожидайте...")));
}
if (nextTicks <= 0) {
it.remove();
unfreezePlayer(p, anchor.isDeathPenalty());
if (!anchor.isDeathPenalty()) {
p.connection.send(new ClientboundSetTitleTextPacket(Component.literal("§c§lОХОТА НАЧАЛАСЬ!")));
}
} else {
entry.setValue(new FrozenAnchor(anchor.level(), anchor.x(), anchor.y(), anchor.z(), anchor.yaw(), anchor.pitch(), nextTicks, anchor.isDeathPenalty()));
}
}
}
}

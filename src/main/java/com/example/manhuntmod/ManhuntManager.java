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
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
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
import net.minecraft.world.level.Level;
import java.util.*;

public class ManhuntManager {
    private static final Identifier FREEZE_MOD_ID = Identifier.fromNamespaceAndPath("manhuntmod", "freeze_lock");
    private record FrozenAnchor(ServerLevel level, double x, double y, double z, float yaw, float pitch, long ticksLeft, boolean isDeathPenalty) {}

    private static boolean active = false;
    private static long compassCooldownTicks = 12000;
    private static long deathPenaltyTicks = 900;

    private static final Set<UUID> aliveRunners = new HashSet<>();
    private static final Set<UUID> allRunners = new HashSet<>();
    private static final Set<UUID> hunters = new HashSet<>();
    private static final Map<UUID, FrozenAnchor> frozenHunters = new HashMap<>();
    private static final Map<UUID, GlobalPos> lastKnownPos = new HashMap<>();
    private static final Map<UUID, Map<ResourceKey<Level>, BlockPos>> lastPortals = new HashMap<>();

    private static Component stopBtn() {
        return Component.literal(" [СТОП]").withStyle(s -> s.withColor(ChatFormatting.RED).withBold(true)
                .withClickEvent(new ClickEvent.RunCommand("/stopgame")).withHoverEvent(new HoverEvent.ShowText(Component.literal("Остановить игру"))));
    }

    private static void setRunnerHearts(ServerPlayer p, double hearts) {
        AttributeInstance maxHp = p.getAttribute(Attributes.MAX_HEALTH);
        if (maxHp != null) maxHp.setBaseValue(hearts * 2.0);
        p.setHealth((float) (hearts * 2.0));
    }

    private static void resetPlayerMaxHealth(ServerPlayer p) {
        AttributeInstance maxHp = p.getAttribute(Attributes.MAX_HEALTH);
        if (maxHp != null) maxHp.setBaseValue(20.0);
        if (p.getHealth() > 20.0f) p.setHealth(20.0f);
    }

    public static void startGame(MinecraftServer server, List<ServerPlayer> runners, long startDelay, long compassCd, long deathPenalty, double runnerHearts) {
        stopGame(server, null);
        active = true;
        compassCooldownTicks = compassCd;
        deathPenaltyTicks = deathPenalty;

        for (ServerPlayer r : runners) {
            aliveRunners.add(r.getUUID());
            allRunners.add(r.getUUID());
            lastKnownPos.put(r.getUUID(), GlobalPos.of(r.level().dimension(), r.blockPosition()));
            r.setGameMode(GameType.SURVIVAL);
            r.removeAllEffects();
            setRunnerHearts(r, runnerHearts);
            r.getFoodData().setFoodLevel(20);
        }

        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!allRunners.contains(p.getUUID())) {
                hunters.add(p.getUUID());
                p.setGameMode(GameType.SURVIVAL);
                resetPlayerMaxHealth(p);
                p.setHealth(20.0f);
                p.getFoodData().setFoodLevel(20);
                p.removeAllEffects();
                giveTrackerCompass(p, server);
                if (startDelay > 0) freezePlayer(p, startDelay, false);
            }
        }
        server.getPlayerList().broadcastSystemMessage(Component.literal("§a[Manhunt] Игра началась! Выживших: " + runners.size() + " (" + (int) runnerHearts + "❤), Охотников: " + hunters.size()).append(stopBtn()), false);
    }

    public static void stopGame(MinecraftServer server, String reason) {
        if (server != null) {
            for (UUID id : new ArrayList<>(frozenHunters.keySet())) {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p != null) unfreezePlayer(p, false);
            }
            for (UUID id : allRunners) {
                ServerPlayer r = server.getPlayerList().getPlayer(id);
                if (r != null) resetPlayerMaxHealth(r);
            }
        }
        active = false;
        aliveRunners.clear();
        allRunners.clear();
        hunters.clear();
        frozenHunters.clear();
        lastKnownPos.clear();
        lastPortals.clear();
        if (server != null && reason != null) server.getPlayerList().broadcastSystemMessage(Component.literal(reason), false);
    }

    private static String getDimensionName(ResourceKey<Level> dim) {
        if (dim == Level.OVERWORLD) return "Верхний мир";
        if (dim == Level.NETHER) return "Незер (Ад)";
        if (dim == Level.END) return "Энд (Край)";
        return dim.identifier().getPath();
    }

    private static void freezePlayer(ServerPlayer p, long ticks, boolean isDeathPenalty) {
        if (isDeathPenalty) p.setGameMode(GameType.SPECTATOR);
        p.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, (int) ticks + 20, 1, false, false));
        p.addEffect(new MobEffectInstance(MobEffects.DARKNESS, (int) ticks + 20, 1, false, false));
        AttributeInstance speed = p.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null && !speed.hasModifier(FREEZE_MOD_ID)) speed.addTransientModifier(new AttributeModifier(FREEZE_MOD_ID, -1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        AttributeInstance jump = p.getAttribute(Attributes.JUMP_STRENGTH);
        if (jump != null && !jump.hasModifier(FREEZE_MOD_ID)) jump.addTransientModifier(new AttributeModifier(FREEZE_MOD_ID, -1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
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
        server.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).get(Enchantments.VANISHING_CURSE).ifPresent(e -> compass.enchant(e, 1));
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
        if (frozenHunters.containsKey(hunter.getUUID()) || hunter.getCooldowns().isOnCooldown(stack)) return InteractionResult.FAIL;

        MinecraftServer server = ((ServerLevel) hunter.level()).getServer();
        ResourceKey<Level> hunterDim = hunter.level().dimension();
        ServerPlayer nearestSameDim = null;
        double bestSameDistSq = Double.MAX_VALUE;
        ServerPlayer nearestOtherDim = null;
        BlockPos nearestPortalPos = null;
        double bestPortalDistSq = Double.MAX_VALUE;

        for (UUID runnerId : aliveRunners) {
            ServerPlayer r = server.getPlayerList().getPlayer(runnerId);
            if (r == null || !r.isAlive()) continue;
            r.addEffect(new MobEffectInstance(MobEffects.GLOWING, 200, 0, false, false));

            if (r.level().dimension() == hunterDim) {
                double d = r.distanceToSqr(hunter);
                if (d < bestSameDistSq) { bestSameDistSq = d; nearestSameDim = r; }
            } else {
                Map<ResourceKey<Level>, BlockPos> portals = lastPortals.get(runnerId);
BlockPos portalPos = portals != null ? portals.get(hunterDim) : null;
double d = portalPos != null ? hunter.blockPosition().distSqr(portalPos) : Double.MAX_VALUE - 1;
if (d < bestPortalDistSq) { bestPortalDistSq = d; nearestOtherDim = r; nearestPortalPos = portalPos; }
}
}
if (nearestSameDim != null) {
stack.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(Optional.of(GlobalPos.of(hunterDim, nearestSameDim.blockPosition())), false));
hunter.sendSystemMessage(Component.literal("§e[Компас] Ближайший выживший: §l" + nearestSameDim.getName().getString() + " §r§e(" + (int) Math.sqrt(bestSameDistSq) + " м). Подсветка на 10 сек!"));
} else if (nearestOtherDim != null) {
String dimName = getDimensionName(nearestOtherDim.level().dimension());
String runnerName = nearestOtherDim.getName().getString();
if (nearestPortalPos != null) {
stack.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(Optional.of(GlobalPos.of(hunterDim, nearestPortalPos)), false));
hunter.sendSystemMessage(Component.literal("§e[Компас] §l" + runnerName + " §r§eсейчас в: §6" + dimName + "§e! Портал входа: §fX: " + nearestPortalPos.getX() + ", Y: " + nearestPortalPos.getY() + ", Z: " + nearestPortalPos.getZ() + " §e(" + (int) Math.sqrt(bestPortalDistSq) + " м). Подсветка на 10 сек!"));
} else {
hunter.sendSystemMessage(Component.literal("§e[Компас] §l" + runnerName + " §r§eсейчас в: §6" + dimName + "§e. Подсветка на 10 сек!"));
}
}
((ServerLevel) hunter.level()).playSound(null, hunter.getX(), hunter.getY(), hunter.getZ(), SoundEvents.ENDER_EYE_DEATH, SoundSource.PLAYERS, 1.0f, 1.0f);
hunter.getCooldowns().addCooldown(stack, (int) compassCooldownTicks);
return InteractionResult.SUCCESS;
}
public static void onPlayerDeath(ServerPlayer player) {
if (!active) return;
MinecraftServer server = ((ServerLevel) player.level()).getServer();
if (aliveRunners.remove(player.getUUID())) {
lastKnownPos.remove(player.getUUID());
resetPlayerMaxHealth(player);
player.setGameMode(GameType.SPECTATOR);
server.getPlayerList().broadcastSystemMessage(Component.literal("§c[Manhunt] Выживший §l" + player.getName().getString() + "§r§c выбыл! Осталось: " + aliveRunners.size()), false);
if (aliveRunners.isEmpty()) stopGame(server, "§6§l[Manhunt] Все выжившие погибли! ПОБЕДА ОХОТНИКОВ!");
}
}
public static void onPlayerRespawn(ServerPlayer newPlayer) {
if (!active || !hunters.contains(newPlayer.getUUID())) return;
giveTrackerCompass(newPlayer, ((ServerLevel) newPlayer.level()).getServer());
if (deathPenaltyTicks > 0) {
freezePlayer(newPlayer, deathPenaltyTicks, true);
newPlayer.sendSystemMessage(Component.literal("§c[Manhunt] Ожидание возрождения: " + (deathPenaltyTicks / 20.0) + " сек."));
}
}
public static void tick(MinecraftServer server) {
if (!active) return;
aliveRunners.removeIf(id -> { ServerPlayer r = server.getPlayerList().getPlayer(id); return r == null || !r.isAlive(); });
if (aliveRunners.isEmpty()) { stopGame(server, "§6§l[Manhunt] Выживших больше не осталось! ПОБЕДА ОХОТНИКОВ!"); return; }
for (UUID runnerId : aliveRunners) {
ServerPlayer r = server.getPlayerList().getPlayer(runnerId);
if (r == null) continue;
ResourceKey currentDim = r.level().dimension();
BlockPos currentPos = r.blockPosition();
GlobalPos prev = lastKnownPos.get(runnerId);
if (prev != null && prev.dimension() != currentDim) lastPortals.computeIfAbsent(runnerId, k -> new HashMap<>()).put(prev.dimension(), prev.pos());
lastKnownPos.put(runnerId, GlobalPos.of(currentDim, currentPos));
}
Iterator<Map.Entry<UUID, FrozenAnchor>> it = frozenHunters.entrySet().iterator();
while (it.hasNext()) {
Map.Entry<UUID, FrozenAnchor> entry = it.next();
ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
if (p == null) { it.remove(); continue; }
FrozenAnchor a = entry.getValue();
if (a.isDeathPenalty() && p.gameMode.getGameModeForPlayer() != GameType.SPECTATOR) p.setGameMode(GameType.SPECTATOR);
p.teleportTo(a.level(), a.x(), a.y(), a.z(), Set.of(), a.yaw(), a.pitch(), false);
p.setDeltaMovement(0, 0, 0);
long next = a.ticksLeft() - 1;
if (next % 20 == 0 && next > 0) {
String label = a.isDeathPenalty() ? "§cВозрождение через: §l" + (next / 20) + " сек." : "§eОхота начнётся через: §l" + (next / 20) + " сек.";
p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(label)));
p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal("§7Ожидайте...")));
}
if (next <= 0) {
it.remove();
unfreezePlayer(p, a.isDeathPenalty());
if (!a.isDeathPenalty()) p.connection.send(new ClientboundSetTitleTextPacket(Component.literal("§c§lОХОТА НАЧАЛАСЬ!")));
} else {
entry.setValue(new FrozenAnchor(a.level(), a.x(), a.y(), a.z(), a.yaw(), a.pitch(), next, a.isDeathPenalty()));
}
}
}
}

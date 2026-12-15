package net.ironhorizon.titi;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;

import net.ironhorizon.titi.network.TitiPanelNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

public final class TitiSummoner {
    // All operations are on the owning server thread. Nothing is written to the world save.
    private static final Map<MinecraftServer, Map<UUID, State>> ACTIVE = new IdentityHashMap<>();

    private static final class State {
        private TitiCat cat;
        private Integer lastSummon;
        private Integer lastPanel;
        private int hintIndex;
    }

    private TitiSummoner() {}

    public static void summon(ServerPlayer sender) {
        MinecraftServer server = sender.serverLevel().getServer();
        if (!server.isSameThread()) {
            server.execute(() -> summon(sender));
            return;
        }
        if (!eligible(sender, server)) {
            return;
        }
        var state = ACTIVE.computeIfAbsent(server, ignored -> new HashMap<>())
                .computeIfAbsent(sender.getUUID(), ignored -> new State());
        int now = server.getTickCount();
        if (!TitiPolicy.cooldownReady(now, state.lastSummon, TitiPolicy.SUMMON_COOLDOWN)) {
            return;
        }
        state.lastSummon = now;

        if (state.cat != null) {
            TitiCat old = state.cat;
            state.cat = null;
            boolean nearby = old.isAlive() && old.level() == sender.serverLevel()
                    && old.distanceToSqr(sender) <= TitiPolicy.MAX_OWNER_DISTANCE_SQUARED;
            old.discard();
            if (nearby) {
                status(sender, "dismissed");
                return;
            }
        }

        ServerLevel level = sender.serverLevel();
        TitiCat cat = TitiEntities.TITI.get().create(level);
        if (cat == null) {
            status(sender, "unavailable");
            return;
        }
        if (!findSafePlace(sender, cat)) {
            cat.discard();
            status(sender, "no_space");
            return;
        }
        // Avoid tame() and natural-spawn hooks; no criteria, spawn eggs, items or gifts.
        cat.setOwnerUUID(sender.getUUID());
        cat.setTame(true, false);
        cat.setCustomName(Component.translatable("entity.ironhorizon_titi.titi"));
        cat.setCustomNameVisible(true);
        state.cat = cat;
        if (!level.addFreshEntity(cat)) {
            state.cat = null;
            cat.discard();
            status(sender, "unavailable");
            return;
        }
        status(sender, "summoned");
    }

    static void onChat(ServerChatEvent event) {
        // Do not store, log, transform, or forward any other chat.
        if (!TitiPolicy.acceptsAlias(event.getRawText())) {
            return;
        }
        event.setCanceled(true);
        summon(event.getPlayer());
    }

    static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (event.getTarget() instanceof TitiCat cat) {
            // Mob.interact is final and may use a name tag or other item before mobInteract.
            InteractionResult result = cat.mobInteract(event.getEntity(), event.getHand());
            event.setCancellationResult(result);
            event.setCanceled(true);
        }
    }

    static void openPanel(ServerPlayer sender, TitiCat cat) {
        MinecraftServer server = sender.serverLevel().getServer();
        if (!server.isSameThread() || !eligible(sender, server)
                || !cat.isAlive() || !isActive(sender, cat)
                || cat.distanceToSqr(sender) > 36.0 || !sender.hasLineOfSight(cat)) {
            return;
        }
        State state = stateFor(sender);
        int now = server.getTickCount();
        if (!TitiPolicy.cooldownReady(now, state.lastPanel, TitiPolicy.PANEL_COOLDOWN)) {
            return;
        }
        state.lastPanel = now;
        var hint = TitiGuideService.initialForCat(sender, state.hintIndex++);
        if (TitiPanelNetwork.openFor(sender, hint.title(), hint.body())) {
            TitiGuideService.invalidate(sender);
        }
    }

    static boolean isActive(ServerPlayer owner, TitiCat cat) {
        State state = stateFor(owner);
        return state != null && state.cat == cat
                && cat.level() == owner.serverLevel()
                && owner.getUUID().equals(cat.getOwnerUUID());
    }

    private static State stateFor(ServerPlayer owner) {
        var players = ACTIVE.get(owner.serverLevel().getServer());
        return players == null ? null : players.get(owner.getUUID());
    }

    static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer owner) {
            TitiGuideService.logout(owner);
            MinecraftServer server = owner.serverLevel().getServer();
            var players = ACTIVE.get(server);
            if (players == null) {
                return;
            }
            State state = players.remove(owner.getUUID());
            if (state != null && state.cat != null) {
                state.cat.discard();
            }
            if (players.isEmpty()) {
                ACTIVE.remove(server);
            }
        }
    }

    static void onServerStarted(ServerStartedEvent event) {
        TitiGuideService.start(event.getServer(), FMLPaths.CONFIGDIR.get());
    }

    static void onServerStopped(ServerStoppedEvent event) {
        ACTIVE.remove(event.getServer());
        TitiGuideService.stop(event.getServer());
    }

    static boolean eligible(ServerPlayer sender, MinecraftServer server) {
        return !sender.isSpectator() && sender.isAlive() && !sender.hasDisconnected()
                && server.getPlayerList().getPlayer(sender.getUUID()) == sender;
    }

    private static boolean findSafePlace(ServerPlayer owner, TitiCat cat) {
        ServerLevel level = owner.serverLevel();
        BlockPos origin = owner.blockPosition();
        for (TitiPolicy.Offset offset : TitiPolicy.SPAWN_OFFSETS) {
            BlockPos feet = origin.offset(offset.x(), offset.y(), offset.z());
            BlockPos floor = feet.below();
            BlockPos head = feet.above();
            if (level.isOutsideBuildHeight(floor) || level.isOutsideBuildHeight(head)
                    || !level.getWorldBorder().isWithinBounds(feet) || !level.hasChunkAt(feet)
                    || !level.hasChunkAt(new BlockPos(origin.getX(), feet.getY(), feet.getZ()))
                    || !level.hasChunkAt(new BlockPos(feet.getX(), feet.getY(), origin.getZ()))
                    || !level.getBlockState(feet).isAir() || !level.getBlockState(head).isAir()) {
                continue;
            }
            BlockState ground = level.getBlockState(floor);
            if (!ground.getFluidState().isEmpty() || ground.is(Blocks.MAGMA_BLOCK)
                    || ground.is(Blocks.CAMPFIRE) || ground.is(Blocks.SOUL_CAMPFIRE)
                    || !ground.isFaceSturdy(level, floor, Direction.UP)) {
                continue;
            }
            double x = feet.getX() + 0.5;
            double y = feet.getY();
            double z = feet.getZ() + 0.5;
            if (owner.distanceToSqr(x, y, z) < 1.0) {
                continue;
            }
            cat.moveTo(x, y, z, owner.getYRot(), 0.0F);
            if (level.noCollision(cat, cat.getBoundingBox())
                    && !cat.getBoundingBox().intersects(owner.getBoundingBox())
                    && owner.hasLineOfSight(cat)) {
                return true;
            }
        }
        return false;
    }

    private static void status(ServerPlayer player, String status) {
        player.displayClientMessage(Component.translatable("message.ironhorizon_titi." + status), true);
    }
}

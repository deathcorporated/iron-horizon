package net.ironhorizon.titi.admin;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Server adapter for the separate operator panel. No event, packet or model tools are registered
 * by constructing it. Keep one instance per live Minecraft server.
 */
public final class TitiAdminServer {
    private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private final MinecraftServer server;
    private final TitiAdminPolicy policy;

    public TitiAdminServer(MinecraftServer server) {
        this.server = Objects.requireNonNull(server);
        this.policy = new TitiAdminPolicy(this::currentOnlinePlayer);
    }

    /** Only trusted server configuration may invoke this; never use a player's packet or model output. */
    public void setEnabledFromTrustedServerConfig(boolean enabled) {
        if (!server.isSameThread()) {
            throw new IllegalStateException("Iron Horizon admin policy belongs to the server thread");
        }
        policy.setEnabledFromServer(enabled);
    }

    public TitiAdminPolicy.Result<TitiAdminPolicy.Opened> open(IPayloadContext context) {
        return policy.open(authenticatedCaller(context));
    }

    public TitiAdminPolicy.Result<Void> close(IPayloadContext context, TitiAdminPolicy.SessionKey session) {
        return policy.close(authenticatedCaller(context), session);
    }

    /** Exact full profile name, searched only after permission and live session validation. */
    public TitiAdminPolicy.Result<TitiAdminPolicy.Selection> selectOnlinePlayerNamed(
            IPayloadContext context, TitiAdminPolicy.SessionKey session, String explicitPlayerName) {
        return policy.selectAfterAuthorization(authenticatedCaller(context), session,
                () -> resolveExactOnlineName(explicitPlayerName));
    }

    public TitiAdminPolicy.Result<TitiAdminPolicy.Preview> previewTypedDraft(
            IPayloadContext context, TitiAdminPolicy.SessionKey session, UUID operatorSelectionNonce,
            TitiAdminPolicy.Draft draft) {
        return policy.propose(authenticatedCaller(context), session, operatorSelectionNonce, draft);
    }

    /** Route this only from the operator's separately confirmed exact-preview button. */
    public TitiAdminPolicy.Result<TitiAdminPolicy.Change> confirmUsingPreview(
            IPayloadContext context, TitiAdminPolicy.SessionKey session, UUID previewNonce) {
        return policy.confirm(authenticatedCaller(context), session, previewNonce);
    }

    private UUID resolveExactOnlineName(String exactName) {
        if (!server.isSameThread() || exactName == null || exactName.length() > 16
                || !PLAYER_NAME.matcher(exactName).matches()) {
            return null;
        }
        UUID found = null;
        for (var player : server.getPlayerList().getPlayers()) {
            if (player.connection != null && player.connection.isAcceptingMessages()
                    && exactName.equals(player.getGameProfile().getName())) {
                // Don't guess at an ambiguous exact name on a custom offline server.
                if (found != null) return null;
                found = player.getUUID();
            }
        }
        return found;
    }

    private TitiAdminPolicy.Caller authenticatedCaller(IPayloadContext context) {
        if (!server.isSameThread() || context == null
                || !(context.player() instanceof ServerPlayer sender)
                || sender.getServer() != server
                || server.getPlayerList().getPlayer(sender.getUUID()) != sender
                || sender.connection == null
                || sender.connection != context.listener()
                || !sender.connection.isAcceptingMessages()) {
            return null;
        }
        return new TitiAdminPolicy.Caller(sender.getUUID(), sender.connection);
    }

    private TitiAdminPolicy.OnlinePlayer currentOnlinePlayer(UUID id) {
        if (!server.isSameThread()) {
            return null;
        }
        var online = server.getPlayerList().getPlayer(id);
        if (online == null || online.getServer() != server || online.connection == null
                || !online.connection.isAcceptingMessages()) {
            return null;
        }
        return new TitiAdminPolicy.OnlinePlayer(
                online.getUUID(), online.connection, online.getGameProfile().getName(), online.hasPermissions(2));
    }
}

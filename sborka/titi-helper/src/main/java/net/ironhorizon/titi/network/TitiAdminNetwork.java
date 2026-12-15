package net.ironhorizon.titi.network;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import net.ironhorizon.titi.TitiMod;
import net.ironhorizon.titi.admin.TitiAdminPolicy;
import net.ironhorizon.titi.admin.TitiAdminServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.handling.IPayloadHandler;

/** Separate optional protocol. The ordinary guide has no route into it. */
@EventBusSubscriber(modid = TitiMod.MOD_ID)
public final class TitiAdminNetwork {
    public static final String ENABLE_PROPERTY = "ironhorizon.titi.admin";
    private static final Map<MinecraftServer, Runtime> RUNNING = new ConcurrentHashMap<>();
    private static volatile IPayloadHandler<TitiAdminReplyPayload> clientSink;

    private record Runtime(TitiAdminServer service, TitiAdminRateGate rate) {}

    private TitiAdminNetwork() {}

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("ih-admin-1").optional();
        registrar.playToServer(TitiAdminRequestPayload.TYPE, TitiAdminRequestPayload.CODEC,
                TitiAdminNetwork::receive);
        registrar.playToClient(TitiAdminReplyPayload.TYPE, TitiAdminReplyPayload.CODEC,
                (data, context) -> context.enqueueWork(() -> {
                    var sink = clientSink;
                    if (sink != null) sink.handle(data, context);
                }));
    }

    @SubscribeEvent
    public static void started(ServerStartedEvent event) {
        var server = event.getServer();
        var service = new TitiAdminServer(server);
        service.setEnabledFromTrustedServerConfig(enabledByTrustedProperty());
        RUNNING.put(server, new Runtime(service, new TitiAdminRateGate()));
    }

    @SubscribeEvent
    public static void stopped(ServerStoppedEvent event) {
        RUNNING.remove(event.getServer());
    }

    private static boolean enabledByTrustedProperty() {
        try {
            return Boolean.getBoolean(ENABLE_PROPERTY);
        } catch (SecurityException unavailable) {
            return false;
        }
    }

    public static void bindClient(IPayloadHandler<TitiAdminReplyPayload> sink) {
        if (!FMLEnvironment.dist.isClient()) {
            throw new IllegalStateException("Companion operator panel belongs to the physical client");
        }
        clientSink = Objects.requireNonNull(sink);
    }

    private static void receive(TitiAdminRequestPayload request, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            var server = player.getServer();
            var connection = player.connection;
            if (server == null || !server.isSameThread() || connection == null
                    || connection != context.listener() || !connection.isAcceptingMessages()
                    || !connection.hasChannel(TitiAdminReplyPayload.TYPE)
                    || server.getPlayerList().getPlayer(player.getUUID()) != player) {
                return;
            }
            var runtime = RUNNING.get(server);
            if (runtime == null) return;
            if (!player.hasPermissions(2)) {
                // Invalidate that caller's stale session after a permission loss, without a reply.
                if (request.session() != null) runtime.service().close(context, request.session());
                return;
            }

            var rate = runtime.rate().acquire(player.getUUID());
            TitiAdminReplyPayload reply;
            if (request.operation() == TitiAdminRequestPayload.Operation.CLOSE) {
                // Cancellation is always honored, including while reply traffic is throttled.
                var closed = runtime.service().close(context, request.session());
                if (rate != TitiAdminRateGate.Decision.ALLOW) return;
                reply = closed.ok() ? ok(request, request.session(), 0, null, null, null)
                        : TitiAdminReplyPayload.rejected(request, closed.status());
            } else if (rate == TitiAdminRateGate.Decision.DROP) {
                return;
            } else if (rate == TitiAdminRateGate.Decision.NOTIFY) {
                reply = TitiAdminReplyPayload.rejected(request, TitiAdminPolicy.Status.RATE_LIMITED);
            } else {
                reply = dispatch(runtime.service(), request, context);
            }

            if (connection == player.connection && connection.isAcceptingMessages()
                    && connection.hasChannel(TitiAdminReplyPayload.TYPE) && player.hasPermissions(2)) {
                connection.send(reply);
            }
        });
    }

    private static TitiAdminReplyPayload dispatch(TitiAdminServer service, TitiAdminRequestPayload request,
                                                  IPayloadContext context) {
        return switch (request.operation()) {
            case OPEN -> {
                var result = service.open(context);
                yield result.ok() ? ok(request, result.value().session(), result.value().expiresInMillis(),
                        null, null, null) : TitiAdminReplyPayload.rejected(request, result.status());
            }
            case SELECT_PLAYER -> {
                var result = service.selectOnlinePlayerNamed(context, request.session(), request.text());
                yield result.ok() ? ok(request, request.session(), 0, result.value(), null, null)
                        : TitiAdminReplyPayload.rejected(request, result.status());
            }
            case PREVIEW_TEAM, PREVIEW_LABEL -> {
                var action = request.operation() == TitiAdminRequestPayload.Operation.PREVIEW_TEAM
                        ? TitiAdminPolicy.Action.CREATE_EMPTY_IH_TEAM : TitiAdminPolicy.Action.LABEL_SELECTED_PLAYER;
                var result = service.previewTypedDraft(context, request.session(), request.nonce(),
                        new TitiAdminPolicy.Draft(action, request.text()));
                yield result.ok() ? ok(request, request.session(), 0, null, result.value(), null)
                        : TitiAdminReplyPayload.rejected(request, result.status());
            }
            case CONFIRM -> {
                var result = service.confirmUsingPreview(context, request.session(), request.nonce());
                yield result.ok() ? ok(request, request.session(), 0, null, null, result.value())
                        : TitiAdminReplyPayload.rejected(request, result.status());
            }
            case CLOSE -> throw new IllegalStateException("Admin close is handled before rate restrictions");
        };
    }

    private static TitiAdminReplyPayload ok(TitiAdminRequestPayload request, TitiAdminPolicy.SessionKey session,
                                            int ttl, TitiAdminPolicy.Selection selection,
                                            TitiAdminPolicy.Preview preview, TitiAdminPolicy.Change applied) {
        return new TitiAdminReplyPayload(request.requestId(), request.operation(), TitiAdminPolicy.Status.OK,
                session, ttl, selection, preview, applied);
    }
}

package net.ironhorizon.titi.network;

import java.util.Objects;
import net.ironhorizon.titi.TitiGuideService;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/** Optional guide channels. Common code intentionally has no GUI references and delegates service work. */
public final class TitiGuideNetwork {
    private static volatile IPayloadHandler<TitiGuideReplyPayload> clientSink;

    private TitiGuideNetwork() {}

    static void register(PayloadRegistrar registrar) {
        registrar.playToServer(TitiGuideRequestPayload.TYPE, TitiGuideRequestPayload.CODEC,
                TitiGuideNetwork::request);
        registrar.playToServer(TitiGuideClosePayload.TYPE, TitiGuideClosePayload.CODEC,
                TitiGuideNetwork::close);
        registrar.playToClient(TitiGuideReplyPayload.TYPE, TitiGuideReplyPayload.CODEC, (reply, context) ->
                context.enqueueWork(() -> {
                    var sink = clientSink;
                    if (sink != null) {
                        sink.handle(reply, context);
                    }
                }));
    }

    private static void request(TitiGuideRequestPayload packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer sender
                    && sender.connection == context.listener()
                    && sender.connection.isAcceptingMessages()
                    && sender.connection.hasChannel(TitiGuideReplyPayload.TYPE)
                    && sender.isAlive() && !sender.isSpectator()) {
                TitiGuideService.request(sender, packet);
            }
        });
    }

    private static void close(TitiGuideClosePayload packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer sender
                    && sender.connection == context.listener()) {
                TitiGuideService.close(sender, packet.generation());
            }
        });
    }

    public static void bindClient(IPayloadHandler<TitiGuideReplyPayload> sink) {
        if (!FMLEnvironment.dist.isClient()) {
            throw new IllegalStateException("Companion guide screen belongs to the physical client");
        }
        clientSink = Objects.requireNonNull(sink);
    }

    /** Caller must check that this recipient still owns the addressed generation. Never broadcast. */
    public static boolean replyTo(ServerPlayer recipient, TitiGuideReplyPayload packet) {
        var connection = recipient.connection;
        if (connection == null || !connection.isAcceptingMessages()
                || !connection.hasChannel(TitiGuideReplyPayload.TYPE)
                || !recipient.isAlive() || recipient.isSpectator()) {
            return false;
        }
        connection.send(packet);
        return true;
    }
}

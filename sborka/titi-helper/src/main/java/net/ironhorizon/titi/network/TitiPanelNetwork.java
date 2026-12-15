package net.ironhorizon.titi.network;

import java.util.Objects;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/** Common networking; no references to Minecraft client GUI classes. */
public final class TitiPanelNetwork {
    private static volatile IPayloadHandler<TitiPanelPayload> clientSink;

    private TitiPanelNetwork() {}

    static void register(PayloadRegistrar registrar) {
        registrar.playToClient(TitiPanelPayload.TYPE, TitiPanelPayload.CODEC, (data, context) ->
                context.enqueueWork(() -> {
                    var sink = clientSink;
                    if (sink != null) {
                        sink.handle(data, context);
                    }
                }));
    }

    public static void bindClient(IPayloadHandler<TitiPanelPayload> sink) {
        if (!FMLEnvironment.dist.isClient()) {
            throw new IllegalStateException("Companion screen belongs only to the physical client");
        }
        clientSink = Objects.requireNonNull(sink);
    }

    /** Called only after the companion checks ownership on the server. No broadcasts. */
    public static boolean openFor(ServerPlayer owner, String title, String body) {
        var connection = owner.connection;
        if (connection == null || !connection.isAcceptingMessages()
                || !owner.isAlive() || owner.isSpectator()
                || !connection.hasChannel(TitiPanelPayload.TYPE)) {
            return false;
        }
        connection.send(new TitiPanelPayload(title, body));
        return true;
    }
}

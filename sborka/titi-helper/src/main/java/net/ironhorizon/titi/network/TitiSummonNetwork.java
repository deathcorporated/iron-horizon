package net.ironhorizon.titi.network;

import net.ironhorizon.titi.TitiMod;
import net.ironhorizon.titi.TitiSummoner;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

@EventBusSubscriber(modid = TitiMod.MOD_ID)
public final class TitiSummonNetwork {
    private TitiSummonNetwork() {}

    @SubscribeEvent
    public static void registerPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1").optional();
        registrar.playToServer(
                TitiSummonPayload.TYPE, TitiSummonPayload.CODEC, TitiSummonNetwork::summon);
        TitiPanelNetwork.register(registrar);
        TitiGuideNetwork.register(registrar);
    }

    private static void summon(TitiSummonPayload ignored, IPayloadContext context) {
        context.enqueueWork(() -> {
            // Derive identity from the sending connection, never from client fields.
            if (context.player() instanceof ServerPlayer player && player.isAlive() && !player.isSpectator()) {
                TitiSummoner.summon(player);
            }
        });
    }
}

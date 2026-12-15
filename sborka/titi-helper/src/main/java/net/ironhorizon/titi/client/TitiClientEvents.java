package net.ironhorizon.titi.client;

import net.ironhorizon.titi.TitiEntities;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

@EventBusSubscriber(modid = TitiModel.NAMESPACE, value = Dist.CLIENT)
public final class TitiClientEvents {
    private TitiClientEvents() {}

    @SubscribeEvent
    public static void registerModelLayers(EntityRenderersEvent.RegisterLayerDefinitions event) {
        event.registerLayerDefinition(TitiModel.LAYER, TitiGeometry::createLayer);
    }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(TitiEntities.TITI.get(), TitiRenderer::new);
    }
}

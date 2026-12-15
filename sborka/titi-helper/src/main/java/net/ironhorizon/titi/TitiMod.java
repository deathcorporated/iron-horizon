package net.ironhorizon.titi;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

@Mod(TitiMod.MOD_ID)
public final class TitiMod {
    public static final String MOD_ID = "ironhorizon_titi";

    public TitiMod(IEventBus modBus) {
        TitiEntities.TYPES.register(modBus);
        modBus.addListener(TitiEntities::addAttributes);
        NeoForge.EVENT_BUS.addListener(TitiSummoner::onChat);
        NeoForge.EVENT_BUS.addListener(TitiSummoner::onEntityInteract);
        NeoForge.EVENT_BUS.addListener(TitiSummoner::onLogout);
        NeoForge.EVENT_BUS.addListener(TitiSummoner::onServerStarted);
        NeoForge.EVENT_BUS.addListener(TitiSummoner::onServerStopped);
    }
}

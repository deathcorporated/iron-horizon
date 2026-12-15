package net.ironhorizon.titi.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.ironhorizon.titi.TitiMod;
import net.ironhorizon.titi.network.TitiSummonPayload;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;

@EventBusSubscriber(modid = TitiMod.MOD_ID, value = Dist.CLIENT)
public final class TitiKeyMappings {
    // The pack has many key bindings. Players can choose a free key in Controls.
    private static final KeyMapping SUMMON = new KeyMapping(
            "key.ironhorizon_titi.summon",
            KeyConflictContext.IN_GAME,
            InputConstants.UNKNOWN,
            "key.categories.ironhorizon_titi");
    private static boolean wasHeld;

    private TitiKeyMappings() {}

    @SubscribeEvent
    public static void register(RegisterKeyMappingsEvent event) {
        event.register(SUMMON);
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        // Drain queued clicks even in screens; never replay a GUI click on return.
        boolean clicked = false;
        while (SUMMON.consumeClick()) {
            clicked = true;
        }
        boolean freshPress = clicked && !wasHeld;
        wasHeld = SUMMON.isDown();
        if (!freshPress || SUMMON.getKey().equals(InputConstants.UNKNOWN)) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen != null || minecraft.level == null || minecraft.player == null
                || !minecraft.player.isAlive() || minecraft.player.isSpectator()) {
            return;
        }

        var connection = minecraft.getConnection();
        if (connection != null && connection.hasChannel(TitiSummonPayload.TYPE)) {
            connection.send(TitiSummonPayload.INSTANCE);
        }
    }
}

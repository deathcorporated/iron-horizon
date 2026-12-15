package net.ironhorizon.titi.network;

import net.ironhorizon.titi.TitiMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Invalidate only the matching generation of the real sender's last request. */
public record TitiGuideClosePayload(int generation) implements CustomPacketPayload {
    public static final Type<TitiGuideClosePayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(TitiMod.MOD_ID, "guide_close"));
    public static final StreamCodec<? super RegistryFriendlyByteBuf, TitiGuideClosePayload> CODEC =
            ByteBufCodecs.VAR_INT.map(TitiGuideClosePayload::new, TitiGuideClosePayload::generation);

    public TitiGuideClosePayload {
        TitiGuideRequestPayload.requireGeneration(generation);
    }

    @Override
    public Type<TitiGuideClosePayload> type() {
        return TYPE;
    }
}

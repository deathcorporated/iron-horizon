package net.ironhorizon.titi.network;

import net.ironhorizon.titi.TitiMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** An intent only: the client supplies neither an owner nor a destination. */
public record TitiSummonPayload() implements CustomPacketPayload {
    public static final TitiSummonPayload INSTANCE = new TitiSummonPayload();
    public static final Type<TitiSummonPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(TitiMod.MOD_ID, "summon"));
    public static final StreamCodec<RegistryFriendlyByteBuf, TitiSummonPayload> CODEC =
            StreamCodec.unit(INSTANCE);

    @Override
    public Type<TitiSummonPayload> type() {
        return TYPE;
    }
}

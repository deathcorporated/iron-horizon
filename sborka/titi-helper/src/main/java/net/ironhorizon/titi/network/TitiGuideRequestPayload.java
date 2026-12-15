package net.ironhorizon.titi.network;

import java.util.Objects;
import net.ironhorizon.titi.TitiMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** An explicit panel action: only a local generation, a fixed topic, and a live opt-in. */
public record TitiGuideRequestPayload(int generation, TitiGuideTopic topic, boolean live)
        implements CustomPacketPayload {
    public static final Type<TitiGuideRequestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(TitiMod.MOD_ID, "guide_request"));
    public static final StreamCodec<RegistryFriendlyByteBuf, TitiGuideRequestPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, TitiGuideRequestPayload::generation,
            TitiGuideTopic.CODEC, TitiGuideRequestPayload::topic,
            ByteBufCodecs.BOOL, TitiGuideRequestPayload::live,
            TitiGuideRequestPayload::new);

    public TitiGuideRequestPayload {
        requireGeneration(generation);
        Objects.requireNonNull(topic);
    }

    static void requireGeneration(int generation) {
        if (generation <= 0) {
            throw new IllegalArgumentException("Invalid companion generation");
        }
    }

    @Override
    public Type<TitiGuideRequestPayload> type() {
        return TYPE;
    }
}

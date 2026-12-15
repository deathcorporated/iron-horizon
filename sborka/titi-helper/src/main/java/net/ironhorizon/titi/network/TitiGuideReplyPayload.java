package net.ironhorizon.titi.network;

import io.netty.buffer.ByteBuf;
import java.util.Objects;
import net.ironhorizon.titi.TitiMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Bounded display-only reply. The client never invokes commands or URLs from it. */
public record TitiGuideReplyPayload(int generation, TitiGuideTopic topic, Mode mode, String title, String body)
        implements CustomPacketPayload {
    public enum Mode {
        BOOK(0),
        LIVE(1),
        UNAVAILABLE(2);

        private static final StreamCodec<ByteBuf, Mode> CODEC =
                ByteBufCodecs.VAR_INT.map(Mode::fromWire, value -> value.wireId);
        private final int wireId;

        Mode(int wireId) {
            this.wireId = wireId;
        }

        private static Mode fromWire(int id) {
            return switch (id) {
                case 0 -> BOOK;
                case 1 -> LIVE;
                case 2 -> UNAVAILABLE;
                default -> throw new IllegalArgumentException("Invalid companion response mode");
            };
        }
    }

    public static final Type<TitiGuideReplyPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(TitiMod.MOD_ID, "guide_reply"));
    public static final StreamCodec<RegistryFriendlyByteBuf, TitiGuideReplyPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, TitiGuideReplyPayload::generation,
            TitiGuideTopic.CODEC, TitiGuideReplyPayload::topic,
            Mode.CODEC, TitiGuideReplyPayload::mode,
            ByteBufCodecs.stringUtf8(TitiPanelPayload.TITLE_LIMIT), TitiGuideReplyPayload::title,
            ByteBufCodecs.stringUtf8(TitiPanelPayload.BODY_LIMIT), TitiGuideReplyPayload::body,
            TitiGuideReplyPayload::new);

    public TitiGuideReplyPayload {
        TitiGuideRequestPayload.requireGeneration(generation);
        Objects.requireNonNull(topic);
        Objects.requireNonNull(mode);
        title = TitiPanelPayload.plain(title, TitiPanelPayload.TITLE_LIMIT, false);
        body = TitiPanelPayload.plain(body, TitiPanelPayload.BODY_LIMIT, true);
    }

    @Override
    public Type<TitiGuideReplyPayload> type() {
        return TYPE;
    }
}

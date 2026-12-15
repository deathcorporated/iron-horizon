package net.ironhorizon.titi.network;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/** Stable allowlist, not derived from chat strings or world data. */
public enum TitiGuideTopic {
    NEXT(0, "next"),
    FACTORY(1, "factory"),
    SPACE(2, "space");

    static final StreamCodec<ByteBuf, TitiGuideTopic> CODEC =
            ByteBufCodecs.VAR_INT.map(TitiGuideTopic::fromWire, topic -> topic.wireId);

    private final int wireId;
    private final String key;

    TitiGuideTopic(int wireId, String key) {
        this.wireId = wireId;
        this.key = key;
    }

    public String key() {
        return key;
    }

    private static TitiGuideTopic fromWire(int id) {
        return switch (id) {
            case 0 -> NEXT;
            case 1 -> FACTORY;
            case 2 -> SPACE;
            default -> throw new IllegalArgumentException("Invalid companion topic");
        };
    }
}

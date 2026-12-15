package net.ironhorizon.titi.network;

import java.util.Objects;
import net.ironhorizon.titi.TitiMod;
import net.ironhorizon.titi.admin.TitiAdminPolicy;
import net.ironhorizon.titi.network.TitiAdminRequestPayload.Operation;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record TitiAdminReplyPayload(int requestId, Operation operation, TitiAdminPolicy.Status status,
                                    TitiAdminPolicy.SessionKey session, int sessionTtlMillis,
                                    TitiAdminPolicy.Selection selection, TitiAdminPolicy.Preview preview,
                                    TitiAdminPolicy.Change applied) implements CustomPacketPayload {
    private static final int STATUS_LIMIT = 24;
    private static final int TEAM = 1;
    private static final int LABEL = 2;

    public static final Type<TitiAdminReplyPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(TitiMod.MOD_ID, "titi_admin_reply"));
    public static final StreamCodec<RegistryFriendlyByteBuf, TitiAdminReplyPayload> CODEC = new StreamCodec<>() {
        @Override
        public TitiAdminReplyPayload decode(RegistryFriendlyByteBuf buffer) {
            int id = buffer.readVarInt();
            var op = Operation.read(buffer.readUnsignedByte());
            var status = TitiAdminPolicy.Status.valueOf(buffer.readUtf(STATUS_LIMIT));
            var session = buffer.readBoolean() ? TitiAdminWire.readSession(buffer) : null;
            int ttl = 0;
            TitiAdminPolicy.Selection choice = null;
            TitiAdminPolicy.Preview preview = null;
            TitiAdminPolicy.Change change = null;
            if (status == TitiAdminPolicy.Status.OK) {
                switch (op) {
                    case OPEN -> ttl = buffer.readVarInt();
                    case SELECT_PLAYER -> choice = new TitiAdminPolicy.Selection(
                            buffer.readUUID(), buffer.readUUID(), buffer.readUtf(TitiAdminWire.DISPLAY_LIMIT));
                    case PREVIEW_TEAM, PREVIEW_LABEL -> {
                        var nonce = buffer.readUUID();
                        int age = buffer.readVarInt();
                        preview = new TitiAdminPolicy.Preview(nonce, readChange(buffer), age);
                    }
                    case CONFIRM -> change = readChange(buffer);
                    case CLOSE -> {}
                }
            }
            return new TitiAdminReplyPayload(id, op, status, session, ttl, choice, preview, change);
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, TitiAdminReplyPayload packet) {
            buffer.writeVarInt(packet.requestId);
            buffer.writeByte(packet.operation.wire);
            buffer.writeUtf(packet.status.name(), STATUS_LIMIT);
            buffer.writeBoolean(packet.session != null);
            if (packet.session != null) TitiAdminWire.writeSession(buffer, packet.session);
            if (packet.status != TitiAdminPolicy.Status.OK) return;
            switch (packet.operation) {
                case OPEN -> buffer.writeVarInt(packet.sessionTtlMillis);
                case SELECT_PLAYER -> {
                    buffer.writeUUID(packet.selection.nonce());
                    buffer.writeUUID(packet.selection.targetId());
                    buffer.writeUtf(packet.selection.name(), TitiAdminWire.DISPLAY_LIMIT);
                }
                case PREVIEW_TEAM, PREVIEW_LABEL -> {
                    buffer.writeUUID(packet.preview.nonce());
                    buffer.writeVarInt(packet.preview.expiresInMillis());
                    writeChange(buffer, packet.preview.change());
                }
                case CONFIRM -> writeChange(buffer, packet.applied);
                case CLOSE -> {}
            }
        }
    };

    public TitiAdminReplyPayload {
        Objects.requireNonNull(status);
        Objects.requireNonNull(operation);
        TitiAdminWire.require(requestId > 0, "Invalid admin reply id");
        boolean ok = status == TitiAdminPolicy.Status.OK;
        boolean opened = ok && operation == Operation.OPEN;
        if (opened || operation != Operation.OPEN) {
            TitiAdminWire.requireSession(session);
        } else {
            TitiAdminWire.require(session == null, "Unexpected admin reply session");
        }
        TitiAdminWire.require(opened ? sessionTtlMillis > 0
                && sessionTtlMillis <= TitiAdminWire.OPEN_TTL_LIMIT_MS : sessionTtlMillis == 0,
                "Invalid admin session TTL");
        TitiAdminWire.require((selection != null) == (ok && operation == Operation.SELECT_PLAYER),
                "Invalid admin selection reply");
        if (selection != null) {
            TitiAdminWire.require(selection.nonce() != null
                    && TitiAdminWire.displayName(selection.targetId(), selection.name()),
                    "Invalid admin selection identity");
        }
        TitiAdminWire.require((preview != null) == (ok
                && (operation == Operation.PREVIEW_TEAM || operation == Operation.PREVIEW_LABEL)),
                "Invalid admin preview reply");
        if (preview != null) {
            TitiAdminWire.require(preview.nonce() != null && preview.expiresInMillis() > 0
                    && preview.expiresInMillis() <= TitiAdminWire.PREVIEW_TTL_LIMIT_MS
                    && (operation == Operation.PREVIEW_TEAM
                    ? preview.change() instanceof TitiAdminPolicy.EmptyTeam
                    : preview.change() instanceof TitiAdminPolicy.PlayerLabel), "Invalid admin preview");
            requireChange(preview.change());
        }
        TitiAdminWire.require((applied != null) == (ok && operation == Operation.CONFIRM),
                "Invalid admin application reply");
        if (applied != null) requireChange(applied);
    }

    static TitiAdminReplyPayload rejected(TitiAdminRequestPayload packet, TitiAdminPolicy.Status status) {
        TitiAdminWire.require(status != TitiAdminPolicy.Status.OK, "Expected admin rejection");
        return new TitiAdminReplyPayload(packet.requestId(), packet.operation(), status,
                packet.session(), 0, null, null, null);
    }

    private static void requireChange(TitiAdminPolicy.Change change) {
        if (change instanceof TitiAdminPolicy.EmptyTeam team) {
            TitiAdminWire.require(TitiAdminWire.scopedId(team.namespacedId(), "ih_"), "Invalid IH team id");
        } else if (change instanceof TitiAdminPolicy.PlayerLabel label) {
            TitiAdminWire.require(TitiAdminWire.displayName(label.targetId(), label.name())
                    && TitiAdminWire.scopedId(label.newLabel(), "ih:")
                    && (label.previousLabel() == null || TitiAdminWire.scopedId(label.previousLabel(), "ih:")),
                    "Invalid IH label fields");
        } else {
            throw new IllegalArgumentException("Unknown IH change");
        }
    }

    private static void writeChange(RegistryFriendlyByteBuf buffer, TitiAdminPolicy.Change change) {
        if (change instanceof TitiAdminPolicy.EmptyTeam team) {
            buffer.writeByte(TEAM);
            buffer.writeUtf(team.namespacedId(), TitiAdminWire.SCOPED_ID_LIMIT);
        } else if (change instanceof TitiAdminPolicy.PlayerLabel label) {
            buffer.writeByte(LABEL);
            buffer.writeUUID(label.targetId());
            buffer.writeUtf(label.name(), TitiAdminWire.DISPLAY_LIMIT);
            buffer.writeBoolean(label.previousLabel() != null);
            if (label.previousLabel() != null) buffer.writeUtf(label.previousLabel(), TitiAdminWire.SCOPED_ID_LIMIT);
            buffer.writeUtf(label.newLabel(), TitiAdminWire.SCOPED_ID_LIMIT);
        } else {
            throw new IllegalArgumentException("Unknown IH change");
        }
    }

    private static TitiAdminPolicy.Change readChange(RegistryFriendlyByteBuf buffer) {
        return switch (buffer.readUnsignedByte()) {
            case TEAM -> new TitiAdminPolicy.EmptyTeam(buffer.readUtf(TitiAdminWire.SCOPED_ID_LIMIT));
            case LABEL -> new TitiAdminPolicy.PlayerLabel(
                    buffer.readUUID(), buffer.readUtf(TitiAdminWire.DISPLAY_LIMIT),
                    buffer.readBoolean() ? buffer.readUtf(TitiAdminWire.SCOPED_ID_LIMIT) : null,
                    buffer.readUtf(TitiAdminWire.SCOPED_ID_LIMIT));
            default -> throw new IllegalArgumentException("Unknown IH change");
        };
    }

    @Override
    public Type<TitiAdminReplyPayload> type() {
        return TYPE;
    }
}

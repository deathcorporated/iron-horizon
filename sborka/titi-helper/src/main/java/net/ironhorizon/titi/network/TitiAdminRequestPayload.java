package net.ironhorizon.titi.network;

import java.util.Objects;
import java.util.UUID;
import net.ironhorizon.titi.TitiMod;
import net.ironhorizon.titi.admin.TitiAdminPolicy;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record TitiAdminRequestPayload(int requestId, Operation operation, TitiAdminPolicy.SessionKey session,
                                      UUID nonce, String text) implements CustomPacketPayload {
    public enum Operation {
        OPEN(0), SELECT_PLAYER(1), PREVIEW_TEAM(2), PREVIEW_LABEL(3), CONFIRM(4), CLOSE(5);

        final int wire;

        Operation(int wire) {
            this.wire = wire;
        }

        static Operation read(int wire) {
            return switch (wire) {
                case 0 -> OPEN;
                case 1 -> SELECT_PLAYER;
                case 2 -> PREVIEW_TEAM;
                case 3 -> PREVIEW_LABEL;
                case 4 -> CONFIRM;
                case 5 -> CLOSE;
                default -> throw new IllegalArgumentException("Invalid admin operation");
            };
        }

        boolean usesNonce() {
            return this == PREVIEW_LABEL || this == CONFIRM;
        }

        boolean usesText() {
            return this == SELECT_PLAYER || this == PREVIEW_TEAM || this == PREVIEW_LABEL;
        }
    }

    public static final Type<TitiAdminRequestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(TitiMod.MOD_ID, "titi_admin_request"));
    public static final StreamCodec<RegistryFriendlyByteBuf, TitiAdminRequestPayload> CODEC = new StreamCodec<>() {
        @Override
        public TitiAdminRequestPayload decode(RegistryFriendlyByteBuf buffer) {
            int id = buffer.readVarInt();
            var op = Operation.read(buffer.readUnsignedByte());
            var session = op == Operation.OPEN ? null : TitiAdminWire.readSession(buffer);
            var nonce = op.usesNonce() ? buffer.readUUID() : null;
            var text = op.usesText() ? buffer.readUtf(TitiAdminWire.NAME_LIMIT) : "";
            return new TitiAdminRequestPayload(id, op, session, nonce, text);
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, TitiAdminRequestPayload packet) {
            buffer.writeVarInt(packet.requestId);
            buffer.writeByte(packet.operation.wire);
            if (packet.session != null) TitiAdminWire.writeSession(buffer, packet.session);
            if (packet.nonce != null) buffer.writeUUID(packet.nonce);
            if (packet.operation.usesText()) buffer.writeUtf(packet.text, TitiAdminWire.NAME_LIMIT);
        }
    };

    public TitiAdminRequestPayload {
        Objects.requireNonNull(operation);
        Objects.requireNonNull(text);
        TitiAdminWire.require(requestId > 0, "Invalid admin request id");
        if (operation == Operation.OPEN) {
            TitiAdminWire.require(session == null, "Unexpected admin session");
        } else {
            TitiAdminWire.requireSession(session);
        }
        TitiAdminWire.require(operation.usesNonce() == (nonce != null), "Unexpected admin nonce shape");
        boolean validText = switch (operation) {
            case SELECT_PLAYER -> TitiAdminWire.playerName(text);
            case PREVIEW_TEAM, PREVIEW_LABEL -> TitiAdminWire.slug(text);
            default -> text.isEmpty();
        };
        TitiAdminWire.require(validText, "Invalid admin text field");
    }

    public static TitiAdminRequestPayload open(int id) {
        return new TitiAdminRequestPayload(id, Operation.OPEN, null, null, "");
    }

    public static TitiAdminRequestPayload selectPlayer(int id, TitiAdminPolicy.SessionKey session, String exactName) {
        return new TitiAdminRequestPayload(id, Operation.SELECT_PLAYER, session, null, exactName);
    }

    public static TitiAdminRequestPayload previewTeam(int id, TitiAdminPolicy.SessionKey session, String slug) {
        return new TitiAdminRequestPayload(id, Operation.PREVIEW_TEAM, session, null, slug);
    }

    public static TitiAdminRequestPayload previewLabel(int id, TitiAdminPolicy.SessionKey session,
                                                       UUID selectionNonce, String slug) {
        return new TitiAdminRequestPayload(id, Operation.PREVIEW_LABEL, session, selectionNonce, slug);
    }

    public static TitiAdminRequestPayload confirm(int id, TitiAdminPolicy.SessionKey session, UUID previewNonce) {
        return new TitiAdminRequestPayload(id, Operation.CONFIRM, session, previewNonce, "");
    }

    public static TitiAdminRequestPayload close(int id, TitiAdminPolicy.SessionKey session) {
        return new TitiAdminRequestPayload(id, Operation.CLOSE, session, null, "");
    }

    @Override
    public Type<TitiAdminRequestPayload> type() {
        return TYPE;
    }
}

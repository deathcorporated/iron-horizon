package net.ironhorizon.titi.network;

import java.util.UUID;
import java.util.regex.Pattern;
import net.ironhorizon.titi.admin.TitiAdminPolicy;
import net.minecraft.network.RegistryFriendlyByteBuf;

/** Only bounded typed data for the operator panel, never model text or command input. */
final class TitiAdminWire {
    static final int NAME_LIMIT = 16;
    static final int DISPLAY_LIMIT = 36;
    static final int SCOPED_ID_LIMIT = 19;
    static final int OPEN_TTL_LIMIT_MS = 120_000;
    static final int PREVIEW_TTL_LIMIT_MS = 30_000;

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern SLUG = Pattern.compile("[a-z][a-z0-9_]{0,15}");

    private TitiAdminWire() {}

    static boolean playerName(String value) {
        return value != null && value.length() <= NAME_LIMIT && NAME.matcher(value).matches();
    }

    static boolean slug(String value) {
        return value != null && value.length() <= NAME_LIMIT && SLUG.matcher(value).matches();
    }

    static boolean scopedId(String value, String prefix) {
        return value != null && value.length() <= SCOPED_ID_LIMIT
                && value.startsWith(prefix) && slug(value.substring(prefix.length()));
    }

    static boolean displayName(UUID id, String value) {
        return id != null && (playerName(value) || id.toString().equals(value));
    }

    static void requireSession(TitiAdminPolicy.SessionKey session) {
        require(session != null && session.nonce() != null && session.generation() > 0,
                "Invalid admin session handle");
    }

    static TitiAdminPolicy.SessionKey readSession(RegistryFriendlyByteBuf buffer) {
        var key = new TitiAdminPolicy.SessionKey(buffer.readVarLong(), buffer.readUUID());
        requireSession(key);
        return key;
    }

    static void writeSession(RegistryFriendlyByteBuf buffer, TitiAdminPolicy.SessionKey session) {
        buffer.writeVarLong(session.generation());
        buffer.writeUUID(session.nonce());
    }

    static void require(boolean valid, String why) {
        if (!valid) {
            throw new IllegalArgumentException(why);
        }
    }
}

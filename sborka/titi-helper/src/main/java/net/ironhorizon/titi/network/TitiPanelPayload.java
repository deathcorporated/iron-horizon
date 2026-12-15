package net.ironhorizon.titi.network;

import net.ironhorizon.titi.TitiMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Plain display text for the one recipient of this server-to-client message. */
public record TitiPanelPayload(String title, String body) implements CustomPacketPayload {
    public static final int TITLE_LIMIT = 64;
    public static final int BODY_LIMIT = 384;
    public static final Type<TitiPanelPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(TitiMod.MOD_ID, "open_panel"));
    public static final StreamCodec<RegistryFriendlyByteBuf, TitiPanelPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.stringUtf8(TITLE_LIMIT), TitiPanelPayload::title,
            ByteBufCodecs.stringUtf8(BODY_LIMIT), TitiPanelPayload::body,
            TitiPanelPayload::new);

    public TitiPanelPayload {
        title = plain(title, TITLE_LIMIT, false);
        body = plain(body, BODY_LIMIT, true);
    }

    static String plain(String value, int limit, boolean multiline) {
        if (value == null) {
            return "";
        }

        int end = Math.min(value.length(), limit);
        var text = new StringBuilder(end);
        for (int i = 0; i < end;) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (i > end) {
                break; // The limit must not split a surrogate pair.
            }
            if (cp == '\n') {
                text.append(multiline ? '\n' : ' ');
            } else if (cp == '\r' || cp == '\t') {
                text.append(' ');
            } else {
                int type = Character.getType(cp);
                if (cp != '\u00a7' && !Character.isISOControl(cp)
                        && type != Character.FORMAT && type != Character.SURROGATE) {
                    text.appendCodePoint(cp);
                }
            }
        }
        return text.toString().strip();
    }

    @Override
    public Type<TitiPanelPayload> type() {
        return TYPE;
    }
}

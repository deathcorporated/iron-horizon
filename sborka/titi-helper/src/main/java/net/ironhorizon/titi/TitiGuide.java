package net.ironhorizon.titi;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/** A bundled, bounded offline guide. It never uses player text, accounts or the network. */
public final class TitiGuide {
    public record Hint(String title, String body) {}
    private record Entry(String title, List<String> hints) {}

    private static final String RESOURCE = "/data/ironhorizon_titi/titi_guide.json";
    private static final int MAX_BYTES = 32 * 1024;
    private static final Entry FALLBACK = new Entry("Первые шаги", List.of(
            "Открой книгу заданий Iron Horizon. Выбери доступную ветку и проверь рецепт в JEI."));
    private static final Map<String, Entry> ENTRIES = load();

    private TitiGuide() {}

    public static Hint topic(String id) {
        return topic(id, 0);
    }

    public static Hint topic(String id, int index) {
        Entry entry = lookup(id);
        return new Hint(entry.title(), entry.hints().get(Math.floorMod(index, entry.hints().size())));
    }

    public static List<String> choices(String id) {
        return lookup(id).hints();
    }

    private static Entry lookup(String id) {
        Entry entry = id == null ? null : ENTRIES.get(id);
        return entry != null ? entry : ENTRIES.getOrDefault("general", FALLBACK);
    }

    private static Map<String, Entry> load() {
        try (var stream = TitiGuide.class.getResourceAsStream(RESOURCE)) {
            if (stream == null) {
                return Map.of();
            }
            byte[] data = stream.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) {
                return Map.of();
            }
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            try (var reader = new JsonReader(new StringReader(text))) {
                reader.setLenient(false);
                return readEntries(reader);
            }
        } catch (IOException | RuntimeException ignored) {
            return Map.of(); // Only trusted static fallback. No raw resource or chat in logs.
        }
    }

    private static Map<String, Entry> readEntries(JsonReader reader) throws IOException {
        var result = new LinkedHashMap<String, Entry>();
        reader.beginArray();
        while (reader.hasNext()) {
            if (result.size() == 64) {
                throw new IOException("Too many topics");
            }
            String id = null;
            String title = null;
            String quest = null;
            List<String> hints = null;
            reader.beginObject();
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "id" -> {
                        if (id != null) throw new IOException("Duplicate id");
                        id = text(reader, 48);
                    }
                    case "title" -> {
                        if (title != null) throw new IOException("Duplicate title");
                        title = text(reader, 64);
                    }
                    case "hints" -> {
                        if (hints != null) throw new IOException("Duplicate hints");
                        var lines = new ArrayList<String>();
                        reader.beginArray();
                        while (reader.hasNext()) {
                            if (lines.size() == 8) throw new IOException("Too many hints");
                            lines.add(text(reader, 384));
                        }
                        reader.endArray();
                        hints = List.copyOf(lines);
                    }
                    case "questId" -> {
                        if (quest != null) throw new IOException("Duplicate quest");
                        quest = text(reader, 16);
                        if (!quest.matches("[0-9A-Fa-f]{16}")) throw new IOException("Invalid quest");
                    }
                    default -> throw new IOException("Unexpected field");
                }
            }
            reader.endObject();
            if (id == null || !id.matches("[a-z0-9]+(?:_[a-z0-9]+)*")
                    || title == null || hints == null || hints.isEmpty()
                    || result.putIfAbsent(id, new Entry(title, hints)) != null) {
                throw new IOException("Invalid topic");
            }
        }
        reader.endArray();
        if (reader.peek() != JsonToken.END_DOCUMENT || !result.containsKey("general")) {
            throw new IOException("Missing general or trailing guide input");
        }
        return Map.copyOf(result);
    }

    private static String text(JsonReader reader, int maxLength) throws IOException {
        if (reader.peek() != JsonToken.STRING) throw new IOException("Expected text");
        String value = reader.nextString();
        if (value.isBlank() || value.length() > maxLength || value.indexOf('§') >= 0
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IOException("Out-of-range text");
        }
        return value;
    }
}

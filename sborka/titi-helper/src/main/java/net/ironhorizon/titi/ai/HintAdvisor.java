package net.ironhorizon.titi.ai;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Optional, read-only preference cache; this class has no network or credentials. */
public final class HintAdvisor {
    public static final String FILE_NAME = "ironhorizon-titi-ai-hints.tsv";
    static final String VERSION = "ironhorizon-titi-advice-v1";
    private static final int MAX_BYTES = 2048;
    private static final int MAX_CHOICES = 24;
    private static final Pattern TOPIC_ID = Pattern.compile("[a-z][a-z0-9_]{0,47}");
    private static final Pattern HINT_ID = Pattern.compile("h_[0-9a-f]{16}");
    private static final HintAdvisor DISABLED = new HintAdvisor(Map.of());
    private final Map<String, String> preferences;

    private HintAdvisor(Map<String, String> preferences) {
        this.preferences = Map.copyOf(preferences);
    }

    public static HintAdvisor disabled() {
        return DISABLED;
    }

    /** Call once during server setup, not from a key or interaction callback. */
    public static HintAdvisor load(Path configDir) {
        var path = configDir.resolve(FILE_NAME);
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return DISABLED;
            try (var stream = Channels.newInputStream(Files.newByteChannel(
                    path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                var bytes = stream.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) return DISABLED;
                var lines = new String(bytes, StandardCharsets.US_ASCII).split("\n", -1);
                if (lines.length < 3 || lines.length - 2 > MAX_CHOICES
                        || !VERSION.equals(lines[0]) || !lines[lines.length - 1].isEmpty()) {
                    return DISABLED;
                }
                var map = new LinkedHashMap<String, String>();
                for (int i = 1; i < lines.length - 1; i++) {
                    var fields = lines[i].split("\t", -1);
                    if (fields.length != 2 || !TOPIC_ID.matcher(fields[0]).matches()
                            || !HINT_ID.matcher(fields[1]).matches()
                            || map.putIfAbsent(fields[0], fields[1]) != null) {
                        return DISABLED;
                    }
                }
                return new HintAdvisor(map);
            }
        } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            return DISABLED;
        }
    }

    /** Preference only: neither the topic nor the list of allowed hints may be chosen by AI. */
    public String prefer(String topicId, List<String> allowedHints) {
        return select(topicId, allowedHints).text();
    }

    public record Selection(String text, boolean preferred) {}

    public Selection select(String topicId, List<String> allowedHints) {
        if (allowedHints.isEmpty()) throw new IllegalArgumentException("Expected a local hint");
        var selected = topicId == null ? null : preferences.get(topicId);
        if (selected != null) {
            for (var hint : allowedHints) {
                if (selected.equals(hintId(hint))) return new Selection(hint, true);
            }
        }
        return new Selection(allowedHints.getFirst(), false);
    }

    /** A strict ID-only adapter when the caller already built an allowlist. */
    public static String choose(String fallbackId, Set<String> allowedIds, String locallyCachedId) {
        return locallyCachedId != null && HINT_ID.matcher(locallyCachedId).matches()
                && allowedIds.contains(locallyCachedId) ? locallyCachedId : fallbackId;
    }

    public static String hintId(String hint) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(hint.getBytes(StandardCharsets.UTF_8));
            return "h_" + HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Java SHA-256 support is required", impossible);
        }
    }
}

package net.ironhorizon.titi;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Bundled quest facts and pure, deterministic recommendations. No world, client or network access. */
final class TitiStageIndex {
    static final String RESOURCE = "/data/ironhorizon_titi/titi_rag.json";
    private static final int MAX_BYTES = 64 * 1024;
    private static final int MAX_STAGES = 32;
    private static final Pattern SLUG = Pattern.compile("[a-z][a-z0-9_]{0,43}");
    private static final Pattern QUEST = Pattern.compile("[0-9A-Fa-f]{16}");
    private static final Pattern MOD = Pattern.compile("[a-z][a-z0-9_]{0,63}");
    private static final Pattern ITEM = Pattern.compile("[a-z][a-z0-9_]{0,63}:[a-z0-9/._-]{1,128}");
    private static final Pattern SOURCE = Pattern.compile("[A-Za-z0-9_.\\-/#:]{1,240}");

    record Stage(String id, String topicId, String title, long questId, String item,
                 List<String> requires, Set<Long> questRequires, String branch, int priority,
                 List<String> mods, List<String> hints, List<String> sources) {}
    record Route(String id, String title, List<String> stages) {}
    /** Only an already-authenticated server-side reader may populate this snapshot. */
    record Progress(Map<Long, Boolean> completed, Set<Long> matchedQuestDependencies) {
        static final Progress UNAVAILABLE = new Progress(Map.of(), Set.of());
        Progress {
            completed = Map.copyOf(completed);
            matchedQuestDependencies = Set.copyOf(matchedQuestDependencies);
        }
        boolean available() { return !completed.isEmpty(); }
        boolean done(long quest) { return Boolean.TRUE.equals(completed.get(quest)); }
    }
    record Recommendation(Stage stage, boolean verified, boolean prerequisite) {}
    private record Search(String stage, int distance) {}

    private final List<Stage> stages;
    private final Map<String, Stage> byId;
    private final Map<String, Route> routes;

    private TitiStageIndex(List<Stage> stages, Map<String, Stage> byId, Map<String, Route> routes) {
        this.stages = List.copyOf(stages);
        this.byId = Map.copyOf(byId);
        this.routes = Map.copyOf(routes);
    }

    static Optional<TitiStageIndex> bundled() {
        try (var stream = TitiStageIndex.class.getResourceAsStream(RESOURCE)) {
            return stream == null ? Optional.empty() : read(stream);
        } catch (IOException ignored) {
            return Optional.empty();
        }
    }

    static Optional<TitiStageIndex> read(InputStream stream) {
        try {
            byte[] data = stream.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) return Optional.empty();
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            try (var reader = new JsonReader(new StringReader(text))) {
                reader.setLenient(false);
                return Optional.of(parse(reader));
            }
        } catch (IOException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    List<Stage> stages() { return stages; }

    Optional<Recommendation> recommend(String routeId, Progress progress) {
        Route route = routeId == null ? null : routes.get(routeId);
        if (routeId != null && route == null) return Optional.empty();
        var targets = route == null ? stages : stages.stream()
                .filter(stage -> route.stages().contains(stage.id())).toList();
        if (!progress.available()) {
            // No inference from experience level, inventory, client claims, or compact edges.
            return route == null || targets.isEmpty() ? Optional.empty()
                    : Optional.of(new Recommendation(targets.getFirst(), false, false));
        }
        for (var stage : targets) {
            if (ready(stage, progress)) return Optional.of(new Recommendation(stage, true, false));
        }
        if (route == null) return Optional.empty();

        // Look only at selected ancestors of unfinished targets; never invent omitted quest facts.
        var queue = new ArrayDeque<Search>();
        var visited = new HashSet<String>();
        for (var stage : targets) {
            if (!progress.done(stage.questId())) {
                for (String parent : stage.requires()) queue.addLast(new Search(parent, 1));
            }
        }
        Stage best = null;
        int bestDistance = Integer.MAX_VALUE;
        while (!queue.isEmpty()) {
            var next = queue.removeFirst();
            if (next.distance() > bestDistance) break;
            if (!visited.add(next.stage())) continue;
            var stage = byId.get(next.stage());
            if (progress.done(stage.questId())) continue;
            if (ready(stage, progress)
                    && (best == null || next.distance() < bestDistance || stage.priority() < best.priority())) {
                best = stage;
                bestDistance = next.distance();
            }
            for (String parent : stage.requires()) queue.addLast(new Search(parent, next.distance() + 1));
        }
        return best == null ? Optional.empty() : Optional.of(new Recommendation(best, true, true));
    }

    private static boolean ready(Stage stage, Progress progress) {
        // False means known incomplete, not absence. Also require exact live topology for this stage.
        return Boolean.FALSE.equals(progress.completed().get(stage.questId()))
                && progress.matchedQuestDependencies().contains(stage.questId())
                && stage.questRequires().stream().allMatch(progress::done);
    }

    private static TitiStageIndex parse(JsonReader reader) throws IOException {
        var stageList = new ArrayList<Stage>();
        var routes = new LinkedHashMap<String, Route>();
        var seen = new HashSet<String>();
        reader.beginObject();
        while (reader.hasNext()) {
            switch (field(reader, seen)) {
                case "schema" -> {
                    if (number(reader) != 1) throw invalid();
                }
                case "stages" -> {
                    reader.beginArray();
                    while (reader.hasNext()) {
                        if (stageList.size() == MAX_STAGES) throw invalid();
                        stageList.add(stage(reader));
                    }
                    reader.endArray();
                }
                case "routes" -> {
                    reader.beginArray();
                    while (reader.hasNext()) {
                        if (routes.size() == 16) throw invalid();
                        Route route = route(reader);
                        if (routes.putIfAbsent(route.id(), route) != null) throw invalid();
                    }
                    reader.endArray();
                }
                default -> throw invalid();
            }
        }
        reader.endObject();
        if (!seen.equals(Set.of("schema", "stages", "routes")) || stageList.isEmpty()
                || routes.isEmpty() || reader.peek() != JsonToken.END_DOCUMENT) throw invalid();
        var byId = new LinkedHashMap<String, Stage>();
        var questIds = new HashSet<Long>();
        for (var stage : stageList) {
            if (stage.priority() != byId.size() || !byId.keySet().containsAll(stage.requires())
                    || stage.questRequires().contains(stage.questId()) || !questIds.add(stage.questId())
                    || byId.putIfAbsent(stage.id(), stage) != null) throw invalid();
        }
        // Every selected direct quest dependency must occur earlier, even if a generator omitted
        // its compact edge. Reject mixed/contradictory schema rather than guessing ranking.
        var laterQuestIds = new HashSet<>(questIds);
        var earlierByQuest = new HashMap<Long, String>();
        for (var stage : stageList) {
            laterQuestIds.remove(stage.questId());
            if (stage.questRequires().stream().anyMatch(laterQuestIds::contains)) throw invalid();
            for (long required : stage.questRequires()) {
                var knownStage = earlierByQuest.get(required);
                if (knownStage != null && !stage.requires().contains(knownStage)) throw invalid();
            }
            earlierByQuest.put(stage.questId(), stage.id());
        }
        for (var route : routes.values()) {
            if (!byId.keySet().containsAll(route.stages())) throw invalid();
        }
        return new TitiStageIndex(stageList, byId, routes);
    }

    private static Stage stage(JsonReader reader) throws IOException {
        var seen = new HashSet<String>();
        String id = null, topicId = null, title = null, item = null, branch = null;
        long quest = 0;
        int priority = -1;
        List<String> requires = List.of(), mods = List.of(), hints = List.of(), sources = List.of();
        Set<Long> questRequires = Set.of();
        reader.beginObject();
        while (reader.hasNext()) {
            switch (field(reader, seen)) {
                case "id" -> id = match(text(reader, 44), SLUG);
                case "topicId" -> topicId = match(text(reader, 44), SLUG);
                case "title" -> title = text(reader, 64);
                case "questId" -> quest = questId(text(reader, 16));
                case "item" -> item = match(text(reader, 193), ITEM);
                case "requires" -> requires = slugs(reader, MAX_STAGES);
                case "questRequires" -> {
                    var values = new HashSet<Long>();
                    for (String raw : strings(reader, 32, 16)) {
                        if (!values.add(questId(raw))) throw invalid();
                    }
                    questRequires = Set.copyOf(values);
                }
                case "branch" -> branch = match(text(reader, 44), SLUG);
                case "priority" -> priority = number(reader);
                case "mods" -> {
                    mods = strings(reader, 12, 64);
                    for (String mod : mods) match(mod, MOD);
                }
                case "hints" -> hints = strings(reader, 3, 288);
                case "sources" -> {
                    sources = strings(reader, 8, 240);
                    for (String raw : sources) {
                        if (!safeSource(raw)) throw invalid();
                    }
                }
                default -> throw invalid();
            }
        }
        reader.endObject();
        if (!seen.equals(Set.of("id", "topicId", "title", "questId", "item", "requires",
                    "questRequires", "branch", "priority", "mods", "hints", "sources"))
                || mods.isEmpty() || hints.isEmpty() || sources.isEmpty()) throw invalid();
        return new Stage(id, topicId, title, quest, item, requires, questRequires, branch, priority, mods, hints, sources);
    }

    private static Route route(JsonReader reader) throws IOException {
        var seen = new HashSet<String>();
        String id = null, title = null;
        List<String> stages = List.of();
        reader.beginObject();
        while (reader.hasNext()) {
            switch (field(reader, seen)) {
                case "id" -> id = match(text(reader, 44), SLUG);
                case "title" -> title = text(reader, 64);
                case "stages" -> stages = slugs(reader, MAX_STAGES);
                default -> throw invalid();
            }
        }
        reader.endObject();
        if (!seen.equals(Set.of("id", "title", "stages")) || stages.isEmpty()) throw invalid();
        return new Route(id, title, stages);
    }

    private static List<String> slugs(JsonReader reader, int maxCount) throws IOException {
        var result = strings(reader, maxCount, 44);
        for (String value : result) match(value, SLUG);
        return result;
    }

    private static List<String> strings(JsonReader reader, int maxCount, int maxText) throws IOException {
        var all = new ArrayList<String>();
        reader.beginArray();
        while (reader.hasNext()) {
            if (all.size() == maxCount) throw invalid();
            String value = text(reader, maxText);
            if (all.contains(value)) throw invalid();
            all.add(value);
        }
        reader.endArray();
        return List.copyOf(all);
    }

    private static String field(JsonReader reader, Set<String> seen) throws IOException {
        String name = reader.nextName();
        if (!seen.add(name)) throw invalid();
        return name;
    }

    private static int number(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.NUMBER) throw invalid();
        var raw = reader.nextString();
        if (!raw.matches("0|[1-9][0-9]?")) throw invalid();
        return Integer.parseInt(raw);
    }

    private static String text(JsonReader reader, int max) throws IOException {
        if (reader.peek() != JsonToken.STRING) throw invalid();
        var value = reader.nextString();
        if (value.isBlank() || value.length() > max || value.indexOf('§') >= 0
                || value.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                        || Character.getType(cp) == Character.SURROGATE
                        || Character.getType(cp) == Character.FORMAT)) throw invalid();
        return value;
    }

    private static String match(String text, Pattern pattern) throws IOException {
        if (!pattern.matcher(text).matches()) throw invalid();
        return text;
    }

    private static long questId(String text) throws IOException {
        long id = Long.parseUnsignedLong(match(text, QUEST), 16);
        if (id <= 1) throw invalid();
        return id;
    }

    private static boolean safeSource(String value) {
        return SOURCE.matcher(value).matches() && !value.contains("..") && !value.contains("//")
                && (value.startsWith("common/config/ftbquests/") || value.startsWith("kubejs/")
                || value.startsWith("titi-helper/src/main/resources/data/") || value.equals("pack.toml#mods"));
    }

    private static IOException invalid() { return new IOException("Invalid bundled guide index"); }
}

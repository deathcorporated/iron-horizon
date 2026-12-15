package net.ironhorizon.titi;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;

/** Standalone Java 21 tests for ranked offline facts and wrong-owner/stale-panel denials. */
public final class TitiStageIndexTest {
    private static int checks;
    public static void main(String[] args) {
        var index = parse(fixture()).orElseThrow();
        var unknown = TitiStageIndex.Progress.UNAVAILABLE;
        check(index.recommend(null, unknown).isEmpty(), "unverified NEXT should use coarse book");
        var tentative = index.recommend("space", unknown).orElseThrow();
        check(tentative.stage().id().equals("rocket") && !tentative.verified(), "explicit unverified route");
        check(index.recommend("unrecognized", unknown).isEmpty(), "don't substitute unrelated route");

        var started = progress(Map.of(2L,false,3L,false,4L,false,5L,false,6L,false,12L,false));
        check(index.recommend(null, started).orElseThrow().stage().id().equals("root"), "priority first");
        var needed = index.recommend("space", started).orElseThrow();
        check(needed.stage().id().equals("root") && needed.prerequisite() && needed.verified(),
                "find verified compact ancestor without suggesting unrelated ready stage");
        var support = progress(Map.of(2L,true,3L,false,4L,false,5L,false,6L,false,12L,false));
        check(index.recommend("space", support).orElseThrow().stage().id().equals("support"), "nearest prerequisite");
        var noRaw = progress(Map.of(2L,true,3L,true,4L,false,5L,false,6L,false,777L,true));
        check(index.recommend("space", noRaw).isEmpty(), "omitted raw prerequisite missing, no inferred unlock");
        check(index.recommend("factory", noRaw).isEmpty(), "unrelated completion is ignored");
        var wrong = new TitiStageIndex.Progress(Map.of(2L,true,3L,true,4L,false,12L,true), Set.of(2L,3L));
        check(index.recommend("factory", wrong).isEmpty(), "stale live dependencies never declared ready");
        var missingQuest = progress(Map.of(2L,true,3L,true,12L,true));
        check(index.recommend("factory", missingQuest).isEmpty(), "unknown target never counted as incomplete");
        var ready = progress(Map.of(2L,true,3L,true,4L,false,5L,false,12L,true));
        check(index.recommend("factory", ready).orElseThrow().stage().id().equals("factory"), "direct ready wins");
        var finished = progress(Map.of(2L,true,3L,true,4L,true,5L,true,12L,true));
        check(index.recommend("space", finished).isEmpty(), "completed route not re-suggested");

        check(parse(fixture().replace("\"requires\":[]", "\"requires\":[\"rocket\"]")).isEmpty(),
                "reject cycles or forward edges");
        check(parse(fixture().replace("\"questRequires\":[\"0000000000000002\"]",
                "\"questRequires\":[\"0000000000000003\"]")).isEmpty(), "reject self dep");
        check(parse(fixture().replace("\"priority\":1", "\"priority\":0")).isEmpty(), "reject priority overlap");
        check(parse(fixture().replace("\"id\":\"support\"", "\"id\":\"root\"")).isEmpty(), "reject duplicate stage");
        check(parse(fixture().replace("pack.toml#mods", "kubejs/../secret")).isEmpty(), "no resource path traversal");
        check(parse(fixture().replace("\"schema\":1", "\"schema\":\"1\"")).isEmpty(), "typed JSON schema");
        check(parse(fixture() + "{}").isEmpty(), "reject trailing JSON");
        check(parse(fixture() + " ".repeat(65_536)).isEmpty(), "reject oversized index");
        check(parse(fixture().replace("Полезная", "По\u202Eлезная")).isEmpty(), "reject direction override");

        var actual = TitiStageIndex.bundled().orElseThrow();
        check(actual.stages().size() >= 25 && actual.stages().size() <= 32, "actual stage index survives strict parser");
        check(actual.recommend("factory", unknown).isPresent()
                && actual.recommend("space", unknown).isPresent(), "actual route IDs load");
        var freshBook = actual.stages().stream().collect(java.util.stream.Collectors.toMap(
                TitiStageIndex.Stage::questId, stage -> false));
        var firstStep = actual.recommend(null, new TitiStageIndex.Progress(freshBook, freshBook.keySet()))
                .orElseThrow().stage();
        check(firstStep.id().equals("andesite_alloy")
                && firstStep.questId() == 0x6A11C14E83D1B159L
                && firstStep.questRequires().isEmpty(), "real early rooted milestone");
        check(firstStep.hints().size() >= 2, "live choice has real alternatives for a fresh book");

        // Separate connections may represent an equal name/account string; identity still matters.
        Object owner = new String("same"), stranger = new String("same"), level = new Object();
        var gate = new TitiGuideSession(owner);
        check(gate.replace(stranger, level, "factory", 1) == null, "wrong actor cannot open owner session");
        check(!gate.takeBook(null, 10) && !gate.takeLive(null, 10), "no null ticket is accepted");
        var first = gate.replace(owner, level, "factory", 1);
        check(gate.current(owner, level, first) && !gate.current(stranger, level, first), "only actual owner sees ticket");
        check(!gate.current(owner, new Object(), first), "wrong dimension rejected");
        check(!gate.close(stranger, 1) && !gate.close(owner, 0), "wrong actor or old screen cannot close");
        check(gate.takeBook(first, 10) && !gate.takeBook(first, 12), "per-owner book cap");
        check(gate.takeLive(first, 10) && !gate.takeLive(first, 11), "per-owner live cap");
        var newer = gate.replace(owner, level, "space", 2);
        check(newer != null && !gate.current(owner, level, first), "new topic invalidates prior live answer");
        check(gate.replace(owner, level, "factory", 1) == null, "out-of-order request denied");
        check(!gate.takeBook(first, 13) && gate.takeBook(newer, 13), "old ticket cannot reserve a recompute");
        check(!gate.takeLive(newer, 249) && gate.takeLive(newer, 250), "live cap survives topic transition");
        check(gate.close(owner, 2) && !gate.current(owner, level, newer), "dismissal discards async result");
        check(gate.replace(owner, level, "space", 2) == null, "closed generation cannot be reopened");
        var changed = gate.replace(owner, level, "space", 3);
        gate.invalidate();
        check(!gate.current(owner, level, changed) && !gate.takeLive(changed, 1000), "forced close never posts live");
        System.out.println("Chepukha Java 21 rank/parser/session checks: " + checks + " passed.");
    }

    private static void check(boolean actual, String label) {
        checks++;
        if (!actual) throw new AssertionError(label);
    }

    private static java.util.Optional<TitiStageIndex> parse(String json) {
        return TitiStageIndex.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    private static TitiStageIndex.Progress progress(Map<Long, Boolean> known) {
        return new TitiStageIndex.Progress(known, Set.of(2L,3L,4L,5L,6L));
    }

    private static String fixture() {
        var nodes = Arrays.asList(
                stage("root", 2, 0, "[]", "[]"),
                stage("support", 3, 1, "[\"root\"]", "[\"0000000000000002\"]"),
                stage("factory", 4, 2, "[\"root\"]", "[\"0000000000000002\",\"000000000000000C\"]"),
                stage("rocket", 5, 3, "[\"support\",\"factory\"]", "[\"0000000000000003\",\"0000000000000004\"]"),
                stage("unrelated", 6, 4, "[]", "[]"));
        return "{\"schema\":1,\"stages\":[" + String.join(",", nodes) + "],\"routes\":["
                + "{\"id\":\"space\",\"title\":\"Космос\",\"stages\":[\"rocket\"]},"
                + "{\"id\":\"factory\",\"title\":\"Завод\",\"stages\":[\"factory\"]}]}";
    }

    private static String stage(String id, int quest, int priority, String requires, String raw) {
        return """
                {"id":"%s","topicId":"general","title":"Полезная цель","questId":"%016X",
                 "item":"create:precision_mechanism","requires":%s,"questRequires":%s,
                 "branch":"start","priority":%s,"mods":["create"],
                 "hints":["Проверьте рецепт в JEI."],"sources":["pack.toml#mods"]}
                """.formatted(id, quest, requires, raw, priority);
    }
}

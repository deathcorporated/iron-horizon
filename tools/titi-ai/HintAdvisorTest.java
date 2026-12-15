package net.ironhorizon.titi.ai;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

public final class HintAdvisorTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("HintAdvisor assertion failed");
    }

    public static void main(String[] args) throws IOException {
        var first = "Сначала откройте карту.";
        var second = "Проверьте рецепт в JEI.";
        var fallback = new HintAdvisor.Selection(first, false);
        var allowed = List.of(first, second);
        var selection = "h_73057fa6fed681e7";
        var header = HintAdvisor.VERSION + "\n";
        var validCache = header + "general\t" + selection + "\n";
        check(HintAdvisor.hintId(first).equals("h_bcf841d3e523dd70"));
        check(HintAdvisor.hintId(second).equals(selection));
        check(HintAdvisor.choose("book", Set.of(selection), selection).equals(selection));
        check(HintAdvisor.choose("book", Set.of(selection), "unknown").equals("book"));

        var dir = Files.createTempDirectory("titi-ai-test");
        var file = dir.resolve(HintAdvisor.FILE_NAME);
        try {
            check(HintAdvisor.load(dir).select("general", allowed).equals(fallback));
            Files.writeString(file, validCache);
            var advisor = HintAdvisor.load(dir);
            check(advisor.select("general", allowed).equals(new HintAdvisor.Selection(second, true)));
            check(advisor.select("another_topic", allowed).equals(fallback));
            check(advisor.select("general", List.of(first, second + " Исправлено.")).equals(fallback));
            for (var invalid : List.of(
                    "", validCache + "general\t" + selection + "\n",
                    validCache.substring(0, validCache.length() - 1),
                    validCache + "x".repeat(3000), header + "general\tinvalid\n")) {
                Files.writeString(file, invalid);
                check(HintAdvisor.load(dir).select("general", allowed).equals(fallback));
            }
            if (!System.getProperty("os.name").startsWith("Windows")) {
                var target = dir.resolve("untrusted-target");
                try {
                    Files.delete(file);
                    Files.writeString(target, validCache);
                    Files.createSymbolicLink(file, target);
                    check(HintAdvisor.load(dir).select("general", allowed).equals(fallback));
                } finally {
                    Files.deleteIfExists(target);
                }
            }
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
        System.out.println("PASS: known cross-language IDs, off-by-default cache, strict allowlist, malformed cache and symlink rejection");
    }
}

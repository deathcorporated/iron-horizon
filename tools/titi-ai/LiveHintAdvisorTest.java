package net.ironhorizon.titi.ai;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Invoked by the loopback Node fixture, never by Minecraft against a real provider. */
public final class LiveHintAdvisorTest {
    private static final UUID OWNER = UUID.fromString("17d85540-abf0-4bdb-b002-3a35756280c8");
    private static final UUID FOREIGN = UUID.fromString("17d85540-abf0-4bdb-b002-3a35756280c9");

    private static void require(boolean value, String issue) {
        if (!value) throw new AssertionError(issue);
    }

    public static void main(String[] args) throws Exception {
        String mode = args[1];
        String topic = args[2];
        List<String> options = List.of(args[3], args[4]);
        try (var advisor = LiveHintAdvisor.load(Path.of(args[0]))) {
            var fallback = new HintAdvisor.Selection(options.getFirst(), false);
            require(!advisor.allows(FOREIGN), "never enable a foreign account");
            if (mode.equals("disabled")) {
                require(!advisor.allows(OWNER) && advisor.select(OWNER, topic, options, fallback.text()).join()
                        .equals(fallback), "no file/no shared settings must stay offline");
                return;
            }
            require(advisor.allows(OWNER), "private pairing loaded");
            require(advisor.select(FOREIGN, topic, options, fallback.text()).join().equals(fallback),
                    "foreign account cannot send");
            require(advisor.select(OWNER, "not/curated", options, fallback.text()).join().equals(fallback),
                    "invalid topic cannot send");
            var start = System.nanoTime();
            var future = advisor.select(OWNER, topic, options, fallback.text());
            require(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2), "don't block on an interaction");
            require(advisor.select(OWNER, topic, options, fallback.text()).join().equals(fallback),
                    "concurrent second request goes offline");
            if (mode.equals("cancel")) {
                // Fixture acknowledges that the socket was already streaming before cancellation.
                var marker = Path.of(args[0], "mock-stream-started");
                while (!Files.exists(marker) && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3)) {
                    Thread.sleep(10);
                }
                require(Files.exists(marker), "the mock stream must start before cancellation");
                require(future.cancel(true), "public future must remain cancelable");
                return;
            }
            var reply = future.get(6, TimeUnit.SECONDS);
            if (mode.equals("live")) {
                require(reply.equals(new HintAdvisor.Selection(options.getLast(), true)), "verified exact live hint");
            } else {
                require(reply.equals(fallback), "invalid, missing or delayed reply must stay offline");
            }
            require(System.nanoTime() - start <= TimeUnit.MILLISECONDS.toNanos(5600), "hard fallback deadline");
        }
    }
}

package net.ironhorizon.titi.ai;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Local, operator-paired bridge. No ChatGPT token, player state, or free text leaves the server. */
public final class LiveHintAdvisor implements AutoCloseable {
    public static final String FILE_NAME = ".env.chepukha-live";
    private static final String PAIR_VERSION = "chepukha-loopback-v1";
    private static final String REQUEST = "chepukha-request-v1";
    private static final String RESPONSE = "chepukha-response-v1";
    private static final String MEDIA_TYPE = "text/plain";
    private static final HexFormat HEX = HexFormat.of();
    private static final Pattern TOPIC_ID = Pattern.compile("[a-z][a-z0-9_-]{0,51}");
    private static final Pattern HINT_ID = Pattern.compile("h_[0-9a-f]{16}");
    private static final Pattern AUTH_TAG = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern PORT = Pattern.compile("[1-9][0-9]{3,4}");
    private static final int RESPONSE_BYTES = 84;
    private static final int DEADLINE_MS = 5000;
    private static final long COOLDOWN_NS = TimeUnit.SECONDS.toNanos(12);
    private static final LiveHintAdvisor DISABLED = new LiveHintAdvisor(null, null, null, null, null);
    private final HttpClient client;
    private final URI endpoint;
    private final SecretKeySpec pairing;
    private final UUID owner;
    private final SecureRandom rng;
    private boolean closed;
    private boolean busy;
    private long nextRequestNs;

    private LiveHintAdvisor(HttpClient client, URI endpoint, SecretKeySpec pairing, UUID owner, SecureRandom rng) {
        this.client = client;
        this.endpoint = endpoint;
        this.pairing = pairing;
        this.owner = owner;
        this.rng = rng;
        this.nextRequestNs = System.nanoTime();
    }

    public static LiveHintAdvisor disabled() {
        return DISABLED;
    }

    /** Read once at server startup. A missing, malformed, or (on POSIX) shared file is off. */
    public static LiveHintAdvisor load(Path configDir) {
        var path = configDir.resolve(FILE_NAME);
        try {
            if (!Files.isDirectory(configDir, LinkOption.NOFOLLOW_LINKS) ||
                    !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return DISABLED;
            var attrs = Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (attrs != null && !Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
                    .containsAll(attrs.readAttributes().permissions())) return DISABLED;
            try (var stream = Channels.newInputStream(Files.newByteChannel(
                    path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                var bytes = stream.readNBytes(161);
                if (bytes.length == 161) return DISABLED;
                var fields = new String(bytes, StandardCharsets.US_ASCII).split("\n", -1);
                if (fields.length != 5 || !PAIR_VERSION.equals(fields[0]) ||
                        !PORT.matcher(fields[1]).matches() || !AUTH_TAG.matcher(fields[3]).matches() ||
                        !fields[4].isEmpty()) return DISABLED;
                int port = Integer.parseInt(fields[1]);
                if (port < 1024 || port > 65535) return DISABLED;
                var owner = UUID.fromString(fields[2]);
                if (!owner.toString().equals(fields[2]) ||
                        (owner.getLeastSignificantBits() | owner.getMostSignificantBits()) == 0) return DISABLED;
                var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofMillis(600)).followRedirects(HttpClient.Redirect.NEVER)
                        .proxy(new ProxySelector() {
                            @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
                            @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
                        }).build();
                var secureRandom = new SecureRandom();
                secureRandom.nextBytes(new byte[16]); // Seed at setup, not on the game thread.
                return new LiveHintAdvisor(client, URI.create("http://127.0.0.1:" + port + "/v1/hint"),
                        new SecretKeySpec(HEX.parseHex(fields[3]), "HmacSHA256"), owner, secureRandom);
            }
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException | SecurityException ignored) {
            return DISABLED;
        }
    }

    private synchronized boolean reserve() {
        long now = System.nanoTime();
        if (closed || busy || now - nextRequestNs < 0) return false;
        busy = true;
        nextRequestNs = now + COOLDOWN_NS;
        return true;
    }

    private synchronized void release() {
        busy = false;
    }

    public boolean allows(UUID player) { return owner != null && owner.equals(player); }

    /** Nonblocking. A true selection means verified LIVE, never book or cache. */
    public CompletableFuture<HintAdvisor.Selection> select(UUID player, String topic, List<String> allowedHints,
            String fallbackText) {
        var fallback = new HintAdvisor.Selection(fallbackText, false);
        if (!allows(player) || topic == null || !TOPIC_ID.matcher(topic).matches() ||
                allowedHints.size() < 2 || allowedHints.size() > 6 || !reserve()) {
            return CompletableFuture.completedFuture(fallback);
        }
        try {
            var local = List.copyOf(allowedHints);
            var random = new byte[16];
            rng.nextBytes(random);
            var nonce = HEX.formatHex(random);
            var signed = REQUEST + "\n" + Instant.now().getEpochSecond() + "\n" + nonce + "\n" + topic + "\n";
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofMillis(DEADLINE_MS))
                    .header("Content-Type", MEDIA_TYPE).header("Accept", MEDIA_TYPE)
                    .POST(HttpRequest.BodyPublishers.ofString(signed + HEX.formatHex(sign(signed)) + "\n",
                            StandardCharsets.US_ASCII)).build();
            var wire = client.sendAsync(request, LiveHintAdvisor::body);
            var outward = new CompletableFuture<HintAdvisor.Selection>();
            outward.whenComplete((result, failure) -> {
                if (!wire.isDone()) wire.cancel(true);
                release();
            });
            wire.handle((response, failure) -> failure == null ?
                            accepted(response.body(), nonce, topic, local, fallback) : fallback)
                    .completeOnTimeout(fallback, DEADLINE_MS, TimeUnit.MILLISECONDS)
                    .whenComplete((result, failure) -> outward.complete(failure == null ? result : fallback));
            return outward;
        } catch (RuntimeException ignored) {
            release();
            return CompletableFuture.completedFuture(fallback);
        }
    }

    private byte[] sign(String signed) {
        try {
            var signer = Mac.getInstance("HmacSHA256");
            signer.init(pairing);
            return signer.doFinal(signed.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("HmacSHA256 required", impossible);
        }
    }

    private HintAdvisor.Selection accepted(byte[] bytes, String nonce, String topic, List<String> hints,
            HintAdvisor.Selection fallback) {
        if (bytes.length != RESPONSE_BYTES) return fallback;
        var fields = new String(bytes, StandardCharsets.US_ASCII).split("\n", -1);
        if (fields.length != 3 || !fields[2].isEmpty() || !HINT_ID.matcher(fields[0]).matches() ||
                !AUTH_TAG.matcher(fields[1]).matches()) return fallback;
        var signed = RESPONSE + "\n" + nonce + "\n" + topic + "\n" + fields[0] + "\n";
        if (!MessageDigest.isEqual(sign(signed), HEX.parseHex(fields[1]))) return fallback;
        for (var hint : hints) {
            if (HintAdvisor.hintId(hint).equals(fields[0])) return new HintAdvisor.Selection(hint, true);
        }
        return fallback;
    }

    private static HttpResponse.BodySubscriber<byte[]> body(HttpResponse.ResponseInfo info) {
        var lengths = info.headers().allValues("content-length");
        return new BoundedBody(info.statusCode() == 200 && lengths.equals(List.of("84")) &&
                info.headers().allValues("content-type").equals(List.of(MEDIA_TYPE)) &&
                info.headers().allValues("content-encoding").isEmpty() &&
                info.headers().allValues("transfer-encoding").isEmpty());
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream data = new ByteArrayOutputStream(RESPONSE_BYTES);
        private final boolean accept;
        private Flow.Subscription subscription;

        private BoundedBody(boolean accept) { this.accept = accept; }
        @Override public CompletionStage<byte[]> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            if (accept) value.request(1); else reject();
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (buffer.remaining() > RESPONSE_BYTES - data.size()) { reject(); return; }
                while (buffer.hasRemaining()) data.write(buffer.get());
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { result.complete(new byte[0]); }
        @Override public void onComplete() { result.complete(data.toByteArray()); }
        private void reject() {
            subscription.cancel();
            result.complete(new byte[0]);
        }
    }

    @Override public void close() {
        synchronized (this) {
            if (client == null || closed) return;
            closed = true;
        }
        client.shutdownNow();
    }
}

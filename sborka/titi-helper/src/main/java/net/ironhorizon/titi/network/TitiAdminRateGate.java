package net.ironhorizon.titi.network;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Server-thread gate: at most six work items and one busy reply per operator per window. */
final class TitiAdminRateGate {
    enum Decision { ALLOW, NOTIFY, DROP }

    static final long WINDOW_NS = 1_000_000_000L;
    static final int BURST = 6;
    static final int MAX_TRACKED = 128;

    private final Map<UUID, Window> operators = new HashMap<>();
    private final LongSupplier now;

    private static final class Window {
        final long start;
        int used;
        boolean notified;

        Window(long start) {
            this.start = start;
        }
    }

    TitiAdminRateGate() {
        this(System::nanoTime);
    }

    TitiAdminRateGate(LongSupplier now) {
        this.now = Objects.requireNonNull(now);
    }

    Decision acquire(UUID trustedOperator) {
        Objects.requireNonNull(trustedOperator);
        long current = now.getAsLong();
        Window bucket = operators.get(trustedOperator);
        if (bucket == null || elapsed(bucket, current)) {
            if (bucket == null && operators.size() >= MAX_TRACKED) {
                operators.values().removeIf(window -> elapsed(window, current));
                if (operators.size() >= MAX_TRACKED) return Decision.DROP;
            }
            bucket = new Window(current);
            operators.put(trustedOperator, bucket);
        }
        if (bucket.used < BURST) {
            ++bucket.used;
            return Decision.ALLOW;
        }
        if (!bucket.notified) {
            bucket.notified = true;
            return Decision.NOTIFY;
        }
        return Decision.DROP;
    }

    private static boolean elapsed(Window bucket, long current) {
        return current - bucket.start >= WINDOW_NS;
    }
}

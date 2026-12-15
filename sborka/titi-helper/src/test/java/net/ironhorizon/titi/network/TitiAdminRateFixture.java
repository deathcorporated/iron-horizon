package net.ironhorizon.titi.network;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

public final class TitiAdminRateFixture {
    public static void main(String[] args) {
        var clock = new AtomicLong(Long.MAX_VALUE - 11);
        var rate = new TitiAdminRateGate(clock::get);
        var first = new UUID(0, 1);
        for (int i = 0; i < TitiAdminRateGate.BURST; ++i) {
            require(rate.acquire(first), TitiAdminRateGate.Decision.ALLOW);
        }
        require(rate.acquire(first), TitiAdminRateGate.Decision.NOTIFY);
        for (int i = 0; i < 10; ++i) {
            require(rate.acquire(first), TitiAdminRateGate.Decision.DROP);
        }
        for (int i = 2; i <= TitiAdminRateGate.MAX_TRACKED; ++i) {
            require(rate.acquire(new UUID(0, i)), TitiAdminRateGate.Decision.ALLOW);
        }
        var over = new UUID(0, TitiAdminRateGate.MAX_TRACKED + 1);
        require(rate.acquire(over), TitiAdminRateGate.Decision.DROP);
        clock.addAndGet(TitiAdminRateGate.WINDOW_NS);
        require(rate.acquire(over), TitiAdminRateGate.Decision.ALLOW);
        require(rate.acquire(first), TitiAdminRateGate.Decision.ALLOW);
        System.out.println("PASS: bounded admin rate window, one busy reply, monotonic wrap and recovery");
    }

    private static void require(TitiAdminRateGate.Decision actual, TitiAdminRateGate.Decision expected) {
        if (actual != expected) throw new AssertionError(actual + " != " + expected);
    }
}

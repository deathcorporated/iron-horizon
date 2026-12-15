package net.ironhorizon.titi;

/** Server-thread request gate; the authentic actor and scope are server object identities. */
final class TitiGuideSession {
    static final int BOOK_COOLDOWN_TICKS = 3;
    static final int LIVE_COOLDOWN_TICKS = 240;
    record Ticket(int generation, Object scope, Object topic) {}

    private final Object owner;
    private int latest;
    private Ticket current;
    private Integer lastBook;
    private Integer lastLive;

    TitiGuideSession(Object owner) {
        this.owner = owner;
    }

    boolean ownedBy(Object actor) {
        return actor == owner;
    }

    Ticket replace(Object actor, Object scope, Object topic, int generation) {
        if (!ownedBy(actor) || generation <= latest || scope == null || topic == null) return null;
        latest = generation;
        current = new Ticket(generation, scope, topic);
        return current;
    }

    boolean current(Object actor, Object scope, Ticket ticket) {
        return ownedBy(actor) && ticket != null && ticket == current && ticket.scope() == scope;
    }

    boolean close(Object actor, int generation) {
        if (!ownedBy(actor) || generation != latest || current == null) return false;
        current = null;
        return true;
    }

    void invalidate() {
        current = null;
    }

    boolean takeBook(Ticket ticket, int now) {
        if (ticket == null || ticket != current || !TitiPolicy.cooldownReady(now, lastBook, BOOK_COOLDOWN_TICKS)) return false;
        lastBook = now;
        return true;
    }

    boolean takeLive(Ticket ticket, int now) {
        if (ticket == null || ticket != current || !TitiPolicy.cooldownReady(now, lastLive, LIVE_COOLDOWN_TICKS)) return false;
        lastLive = now;
        return true;
    }
}

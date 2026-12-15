package net.ironhorizon.titi.client;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import net.ironhorizon.titi.admin.TitiAdminPolicy;
import net.ironhorizon.titi.admin.TitiAdminPolicy.Change;
import net.ironhorizon.titi.admin.TitiAdminPolicy.EmptyTeam;
import net.ironhorizon.titi.admin.TitiAdminPolicy.PlayerLabel;
import net.ironhorizon.titi.admin.TitiAdminPolicy.Preview;
import net.ironhorizon.titi.admin.TitiAdminPolicy.Selection;
import net.ironhorizon.titi.admin.TitiAdminPolicy.SessionKey;
import net.ironhorizon.titi.network.TitiAdminReplyPayload;
import net.ironhorizon.titi.network.TitiAdminRequestPayload;
import net.ironhorizon.titi.network.TitiAdminRequestPayload.Operation;

/** Correlation and expiry for one private operator screen. Server state is always authoritative. */
final class TitiAdminViewState {
    private static final long NANOS_PER_MILLI = 1_000_000L;
    private static final long REPLY_WAIT = 8_000L * NANOS_PER_MILLI;
    private static final int MAX_SESSION_MILLIS = 120_000;
    private static final int MAX_PREVIEW_MILLIS = 30_000;
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern SLUG = Pattern.compile("[a-z][a-z0-9_]{0,15}");

    private record Pending(int id, Operation op, String argument, Change confirmed, long sentAt) {}

    private Pending pending;
    private SessionKey session;
    private long sessionEnd;
    private Selection selection;
    private Preview preview;
    private long previewEnd;
    private Change applied;
    private boolean terminal;
    private String notice = "opening";

    static boolean validName(String name) {
        return name != null && name.length() <= 16 && NAME.matcher(name).matches();
    }

    static boolean validSlug(String slug) {
        return slug != null && slug.length() <= 16 && SLUG.matcher(slug).matches();
    }

    boolean canEdit() {
        return session != null && pending == null && !terminal && preview == null && applied == null;
    }

    Selection selection() { return selection; }
    Preview preview() { return preview; }
    Change applied() { return applied; }
    String notice() { return notice; }

    int secondsLeft(long now) {
        if (preview == null) {
            return 0;
        }
        long remaining = previewEnd - now;
        return remaining <= 0 ? 0 : (int) ((remaining + 999_999_999L) / 1_000_000_000L);
    }

    void resetSelection() {
        if (canEdit()) {
            selection = null;
            notice = "ready";
        }
    }

    TitiAdminRequestPayload open(int id, long now) {
        if (id <= 0 || pending != null || session != null || terminal) {
            return null;
        }
        begin(id, Operation.OPEN, null, null, now, "opening");
        return TitiAdminRequestPayload.open(id);
    }

    TitiAdminRequestPayload selectPlayer(int id, String name, long now) {
        tick(now);
        if (id <= 0 || !canEdit() || !validName(name)) {
            return null;
        }
        selection = null;
        begin(id, Operation.SELECT_PLAYER, name, null, now, "waiting");
        return TitiAdminRequestPayload.selectPlayer(id, session, name);
    }

    TitiAdminRequestPayload preview(int id, boolean label, String slug, long now) {
        tick(now);
        if (id <= 0 || !canEdit() || !validSlug(slug) || (label && selection == null)) {
            return null;
        }
        begin(id, label ? Operation.PREVIEW_LABEL : Operation.PREVIEW_TEAM, slug, null, now, "waiting");
        return label ? TitiAdminRequestPayload.previewLabel(id, session, selection.nonce(), slug)
                : TitiAdminRequestPayload.previewTeam(id, session, slug);
    }

    TitiAdminRequestPayload confirm(int id, long now) {
        tick(now);
        if (id <= 0 || session == null || pending != null || terminal || preview == null) {
            return null;
        }
        var shown = preview;
        preview = null; // No double click, retry, or second confirmation using this nonce.
        begin(id, Operation.CONFIRM, null, shown.change(), now, "confirming");
        return TitiAdminRequestPayload.confirm(id, session, shown.nonce());
    }

    TitiAdminRequestPayload close(int id) {
        var key = session;
        session = null;
        pending = null;
        preview = null;
        selection = null;
        terminal = true;
        return id > 0 && key != null ? TitiAdminRequestPayload.close(id, key) : null;
    }

    private void begin(int id, Operation op, String argument, Change confirmed, long now, String next) {
        pending = new Pending(id, op, argument, confirmed, now);
        notice = next;
    }

    boolean accept(TitiAdminReplyPayload reply, long now) {
        tick(now);
        var wait = pending;
        if (wait == null || reply.requestId() != wait.id() || reply.operation() != wait.op()
                || (wait.op() != Operation.OPEN && !Objects.equals(session, reply.session()))) {
            return false;
        }
        pending = null;
        if (reply.status() != TitiAdminPolicy.Status.OK) {
            var failure = reply.status();
            notice = "status." + failure.name().toLowerCase(Locale.ROOT);
            terminal = wait.op() == Operation.OPEN || switch (failure) {
                case DISABLED, NOT_AUTHORIZED, WRONG_SESSION, EXPIRED -> true;
                default -> false;
            };
            return true;
        }

        switch (wait.op()) {
            case OPEN -> {
                var key = reply.session();
                int ttl = reply.sessionTtlMillis();
                if (key == null || key.generation() <= 0 || key.nonce() == null
                        || ttl <= 0 || ttl > MAX_SESSION_MILLIS) {
                    fail("invalid_reply");
                } else {
                    session = key;
                    // Treat transit as spent time; the server will also check its actual expiry.
                    sessionEnd = wait.sentAt() + ttl * NANOS_PER_MILLI;
                    notice = "ready";
                }
            }
            case SELECT_PLAYER -> {
                var chosen = reply.selection();
                if (chosen == null || chosen.nonce() == null || chosen.targetId() == null
                        || !wait.argument().equals(chosen.name())) {
                    fail("invalid_reply");
                } else {
                    selection = chosen;
                    notice = "selected";
                }
            }
            case PREVIEW_TEAM, PREVIEW_LABEL -> {
                var exact = reply.preview();
                if (!matchesPreview(exact, wait)) {
                    fail("invalid_reply");
                } else {
                    preview = exact;
                    previewEnd = wait.sentAt() + exact.expiresInMillis() * NANOS_PER_MILLI;
                    notice = "review";
                }
            }
            case CONFIRM -> {
                if (!wait.confirmed().equals(reply.applied())) {
                    fail("confirm_unknown");
                } else {
                    applied = reply.applied();
                    terminal = true;
                    notice = "applied";
                }
            }
            default -> fail("invalid_reply");
        }
        tick(now);
        return true;
    }

    private boolean matchesPreview(Preview exact, Pending wait) {
        if (exact == null || exact.nonce() == null || exact.expiresInMillis() <= 0
                || exact.expiresInMillis() > MAX_PREVIEW_MILLIS) {
            return false;
        }
        return switch (wait.op()) {
            case PREVIEW_TEAM -> exact.change() instanceof EmptyTeam team
                    && ("ih_" + wait.argument()).equals(team.namespacedId());
            case PREVIEW_LABEL -> exact.change() instanceof PlayerLabel label && selection != null
                    && selection.targetId().equals(label.targetId()) && selection.name().equals(label.name())
                    && ("ih:" + wait.argument()).equals(label.newLabel())
                    && (label.previousLabel() == null || (label.previousLabel().startsWith("ih:")
                    && validSlug(label.previousLabel().substring(3))));
            default -> false;
        };
    }

    void tick(long now) {
        if (pending != null && now - pending.sentAt() >= REPLY_WAIT) {
            fail(pending.op() == Operation.CONFIRM ? "confirm_unknown" : "timeout");
        } else if (session != null && !terminal && now - sessionEnd >= 0
                && (pending == null || pending.op() != Operation.CONFIRM)) {
            fail("status.expired");
        } else if (preview != null && now - previewEnd >= 0) {
            preview = null;
            notice = "preview_expired";
        }
    }

    void connectionUnavailable() {
        if (!terminal) {
            fail(pending != null && pending.op() == Operation.CONFIRM ? "confirm_unknown" : "no_access");
        }
    }

    private void fail(String reason) {
        pending = null;
        preview = null;
        selection = null;
        terminal = true;
        notice = reason;
    }
}

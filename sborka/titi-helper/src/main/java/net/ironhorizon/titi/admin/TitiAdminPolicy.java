package net.ironhorizon.titi.admin;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Pure, process-local Iron Horizon bookkeeping. It never grants game permissions. */
public final class TitiAdminPolicy {
    private static final Pattern SLUG = Pattern.compile("[a-z][a-z0-9_]{0,15}");
    private static final Pattern PROFILE = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final int MAX_SESSIONS = 32;
    static final int MAX_TEAMS = 64;
    static final int MAX_LABELS = 256;
    private static final long SESSION_TTL = Duration.ofMinutes(2).toNanos();
    private static final long PLAN_TTL = Duration.ofSeconds(30).toNanos();

    public enum Action {
        CREATE_EMPTY_IH_TEAM,
        LABEL_SELECTED_PLAYER
    }

    public enum Status {
        OK, DISABLED, NOT_AUTHORIZED, WRONG_SESSION, EXPIRED, INVALID_DRAFT,
        NO_SELECTION, TARGET_CHANGED, ALREADY_EXISTS, CAPACITY, NO_CHANGE,
        NO_PROPOSAL, STATE_CHANGED, RATE_LIMITED
    }

    public record Result<T>(Status status, T value) {
        public boolean ok() {
            return status == Status.OK;
        }
    }

    /** Must be made from an authenticated transport connection; never decoded from a packet. */
    public record Caller(UUID id, Object authenticatedConnection) {
        public Caller {
            Objects.requireNonNull(id);
            Objects.requireNonNull(authenticatedConnection);
        }
    }

    /** Current server-side facts, with connection compared by object identity. */
    public record OnlinePlayer(UUID id, Object authenticatedConnection, String profileName,
                               boolean canAdminister) {
        public OnlinePlayer {
            Objects.requireNonNull(id);
            Objects.requireNonNull(authenticatedConnection);
        }

        public String safeName() {
            return profileName != null && profileName.length() <= 16 && PROFILE.matcher(profileName).matches()
                    ? profileName : id.toString();
        }
    }

    @FunctionalInterface
    public interface Authority {
        /** Returns null for a player who is not currently connected to this server. */
        OnlinePlayer online(UUID id);
    }

    /** The model cannot include a target, roles, routed commands, or extra fields. */
    public record Draft(Action action, String slug) {
        public Draft {
            Objects.requireNonNull(action);
            if (!validSlug(slug)) {
                throw new IllegalArgumentException("Expected an ASCII slug matching [a-z][a-z0-9_]{0,15}");
            }
        }
    }

    public static Optional<Draft> parseModelDraft(Map<?, ?> readOnlyFields) {
        if (readOnlyFields == null || readOnlyFields.size() != 2
                || !(readOnlyFields.get("action") instanceof String verb)
                || verb.length() > 24
                || !(readOnlyFields.get("slug") instanceof String slug)
                || !validSlug(slug)) {
            return Optional.empty();
        }
        var action = switch (verb) {
            case "create_empty_ih_team" -> Action.CREATE_EMPTY_IH_TEAM;
            case "label_selected_player" -> Action.LABEL_SELECTED_PLAYER;
            default -> null;
        };
        return action == null ? Optional.empty() : Optional.of(new Draft(action, slug));
    }

    private static boolean validSlug(String slug) {
        return slug != null && slug.length() <= 16 && SLUG.matcher(slug).matches();
    }

    private static boolean validStoredName(String value, String prefix) {
        return value != null && value.length() <= prefix.length() + 16
                && value.startsWith(prefix) && validSlug(value.substring(prefix.length()));
    }

    /** Independent of the ordinary guide's client-side generation counter. */
    public record SessionKey(long generation, UUID nonce) {}
    public record Opened(SessionKey session, int expiresInMillis) {}

    /** Minted only for a separate, explicit operator selection, not for model output. */
    public record Selection(UUID nonce, UUID targetId, String name) {}

    public sealed interface Change permits EmptyTeam, PlayerLabel {}

    /** This record is not a scoreboard team or an FTB Teams object. Member list is always empty. */
    public record EmptyTeam(String namespacedId) implements Change {}

    /** Null previousLabel means there wasn't a label. Labels never become entity tags. */
    public record PlayerLabel(UUID targetId, String name, String previousLabel, String newLabel)
            implements Change {}

    /** The UI should display this structured exact change, not the model's description. */
    public record Preview(UUID nonce, Change change, int expiresInMillis) {}

    record Snapshot(Set<String> teamIds, Map<UUID, String> labels) {}

    private record Selected(Selection visible, Object targetConnection) {}
    private record Pending(UUID nonce, long expires, long revision, Change change, Selected selected) {}

    private static final class Session {
        final SessionKey key;
        final Object ownerConnection;
        final long expires;
        Selected selected;
        Pending pending;

        Session(SessionKey key, Object ownerConnection, long expires) {
            this.key = key;
            this.ownerConnection = ownerConnection;
            this.expires = expires;
        }
    }

    private final Authority authority;
    private final LongSupplier nanoTime;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Set<String> teams = new HashSet<>();
    private final Map<UUID, String> labels = new HashMap<>();
    private boolean enabled;
    private long generation;
    private long revision;

    public TitiAdminPolicy(Authority authority) {
        this(authority, System::nanoTime);
    }

    TitiAdminPolicy(Authority authority, LongSupplier nanoTime) {
        this.authority = Objects.requireNonNull(authority);
        this.nanoTime = Objects.requireNonNull(nanoTime);
    }

    /** Trusted server initialization/reconfiguration only: there is no client toggle. */
    public synchronized void setEnabledFromServer(boolean next) {
        if (enabled != next) {
            enabled = next;
            sessions.clear();
        }
    }

    public synchronized Result<Opened> open(Caller caller) {
        var gate = authorize(caller);
        if (!gate.ok()) {
            return reject(gate.status());
        }
        long now = nanoTime.getAsLong();
        sessions.entrySet().removeIf(entry -> expired(entry.getValue().expires, now));
        if (!sessions.containsKey(caller.id()) && sessions.size() >= MAX_SESSIONS) {
            return reject(Status.CAPACITY);
        }
        generation = Math.incrementExact(generation);
        var key = new SessionKey(generation, UUID.randomUUID());
        sessions.put(caller.id(), new Session(key, caller.authenticatedConnection(), now + SESSION_TTL));
        return success(new Opened(key, millis(SESSION_TTL)));
    }

    public synchronized Result<Void> close(Caller caller, SessionKey key) {
        var gate = checkSession(caller, key, nanoTime.getAsLong());
        if (!gate.ok()) {
            return reject(gate.status());
        }
        sessions.remove(caller.id());
        return success(null);
    }

    /** Only the explicit, authenticated player chooser calls this method. */
    public Result<Selection> selectOnlinePlayer(Caller caller, SessionKey key, UUID targetId) {
        return selectAfterAuthorization(caller, key, () -> targetId);
    }

    synchronized Result<Selection> selectAfterAuthorization(Caller caller, SessionKey key,
                                                            Supplier<UUID> resolveFromTrustedServer) {
        var gate = checkSession(caller, key, nanoTime.getAsLong());
        if (!gate.ok()) {
            return reject(gate.status());
        }
        var session = gate.value();
        // An attempted selection change also invalidates a previous confirmation.
        session.pending = null;
        session.selected = null;
        var target = online(resolveFromTrustedServer.get());
        if (target == null) {
            return reject(Status.TARGET_CHANGED);
        }
        var selection = new Selection(UUID.randomUUID(), target.id(), target.safeName());
        session.selected = new Selected(selection, target.authenticatedConnection());
        return success(selection);
    }

    /**
     * Preview only. For a label, use the selection nonce captured at the trusted operator's request,
     * not a UUID or selector supplied by the model. For an empty team, selectionNonce must be null.
     */
    public synchronized Result<Preview> propose(Caller caller, SessionKey key,
                                                UUID selectionNonce, Draft draft) {
        long now = nanoTime.getAsLong();
        var gate = checkSession(caller, key, now);
        if (!gate.ok()) {
            return reject(gate.status());
        }
        var session = gate.value();
        session.pending = null;
        if (draft == null) {
            return reject(Status.INVALID_DRAFT);
        }
        Change change;
        Selected targetSelection = null;
        if (draft.action() == Action.CREATE_EMPTY_IH_TEAM) {
            if (selectionNonce != null) {
                return reject(Status.INVALID_DRAFT);
            }
            String name = "ih_" + draft.slug();
            if (teams.contains(name)) {
                return reject(Status.ALREADY_EXISTS);
            }
            if (teams.size() >= MAX_TEAMS) {
                return reject(Status.CAPACITY);
            }
            change = new EmptyTeam(name);
        } else if (draft.action() == Action.LABEL_SELECTED_PLAYER) {
            targetSelection = session.selected;
            if (targetSelection == null || !targetSelection.visible().nonce().equals(selectionNonce)) {
                return reject(Status.NO_SELECTION);
            }
            var target = targetSelection.visible();
            if (!sameOnlinePlayer(targetSelection)) {
                return reject(Status.TARGET_CHANGED);
            }
            String previous = labels.get(target.targetId());
            String next = "ih:" + draft.slug();
            if (next.equals(previous)) {
                return reject(Status.NO_CHANGE);
            }
            if (previous == null && labels.size() >= MAX_LABELS) {
                return reject(Status.CAPACITY);
            }
            change = new PlayerLabel(target.targetId(), target.name(), previous, next);
        } else {
            return reject(Status.INVALID_DRAFT);
        }
        long ttl = Math.min(PLAN_TTL, session.expires - now);
        var nonce = UUID.randomUUID();
        session.pending = new Pending(nonce, now + ttl, revision, change, targetSelection);
        return success(new Preview(nonce, change, millis(ttl)));
    }

    /**
     * Call only after a real operator confirms the displayed exact preview.
     * The request carries identity handles, never replacement values or another action.
     */
    public synchronized Result<Change> confirm(Caller caller, SessionKey key, UUID proposalNonce) {
        long now = nanoTime.getAsLong();
        var gate = checkSession(caller, key, now);
        if (!gate.ok()) {
            return reject(gate.status());
        }
        var session = gate.value();
        var plan = session.pending;
        if (plan == null || !plan.nonce().equals(proposalNonce)) {
            return reject(Status.NO_PROPOSAL);
        }

        // Consume a matching plan before any further check; failure cannot revive it.
        session.pending = null;
        if (expired(plan.expires(), now)) {
            return reject(Status.EXPIRED);
        }
        if (plan.revision() != revision) {
            return reject(Status.STATE_CHANGED);
        }

        long nextRevision = Math.incrementExact(revision);
        if (plan.change() instanceof EmptyTeam team) {
            if (!validStoredName(team.namespacedId(), "ih_")) {
                return reject(Status.INVALID_DRAFT);
            }
            if (teams.contains(team.namespacedId())) {
                return reject(Status.ALREADY_EXISTS);
            }
            if (teams.size() >= MAX_TEAMS) {
                return reject(Status.CAPACITY);
            }
            teams.add(team.namespacedId());
        } else if (plan.change() instanceof PlayerLabel label) {
            if (!validStoredName(label.newLabel(), "ih:")) {
                return reject(Status.INVALID_DRAFT);
            }
            if (session.selected != plan.selected() || !sameOnlinePlayer(plan.selected())) {
                return reject(Status.TARGET_CHANGED);
            }
            if (!Objects.equals(label.previousLabel(), labels.get(label.targetId()))) {
                return reject(Status.STATE_CHANGED);
            }
            if (label.previousLabel() == null && labels.size() >= MAX_LABELS) {
                return reject(Status.CAPACITY);
            }
            labels.put(label.targetId(), label.newLabel());
        } else {
            return reject(Status.INVALID_DRAFT);
        }
        revision = nextRevision;
        return success(plan.change());
    }

    private Result<OnlinePlayer> authorize(Caller caller) {
        if (!enabled) {
            return reject(Status.DISABLED);
        }
        if (caller == null) {
            return reject(Status.NOT_AUTHORIZED);
        }
        var current = online(caller.id());
        if (current == null || current.authenticatedConnection() != caller.authenticatedConnection()) {
            return reject(Status.NOT_AUTHORIZED);
        }
        if (!current.canAdminister()) {
            var session = sessions.get(caller.id());
            if (session != null && session.ownerConnection == current.authenticatedConnection()) {
                sessions.remove(caller.id());
            }
            return reject(Status.NOT_AUTHORIZED);
        }
        return success(current);
    }

    private Result<Session> checkSession(Caller caller, SessionKey key, long now) {
        var gate = authorize(caller);
        if (!gate.ok()) {
            return reject(gate.status());
        }
        var session = sessions.get(caller.id());
        if (session == null || session.ownerConnection != caller.authenticatedConnection()
                || !session.key.equals(key)) {
            return reject(Status.WRONG_SESSION);
        }
        if (expired(session.expires, now)) {
            sessions.remove(caller.id());
            return reject(Status.EXPIRED);
        }
        return success(session);
    }

    private OnlinePlayer online(UUID id) {
        var p = id == null ? null : authority.online(id);
        return p != null && p.id().equals(id) ? p : null;
    }

    private boolean sameOnlinePlayer(Selected choice) {
        if (choice == null) {
            return false;
        }
        var p = online(choice.visible().targetId());
        return p != null && p.authenticatedConnection() == choice.targetConnection()
                && p.safeName().equals(choice.visible().name());
    }

    // nanoTime is monotonic; subtraction also remains correct at long's wrap point.
    private static boolean expired(long deadline, long now) {
        return now - deadline >= 0;
    }

    private static int millis(long nanos) {
        return (int) Math.max(1, nanos / 1_000_000L);
    }

    private static <T> Result<T> success(T value) {
        return new Result<>(Status.OK, value);
    }

    private static <T> Result<T> reject(Status status) {
        return new Result<>(status, null);
    }

    synchronized Snapshot snapshotForFixture() {
        return new Snapshot(Set.copyOf(teams), Map.copyOf(labels));
    }
}

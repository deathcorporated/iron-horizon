package net.ironhorizon.titi.admin;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static net.ironhorizon.titi.admin.TitiAdminPolicy.Action.*;
import static net.ironhorizon.titi.admin.TitiAdminPolicy.Status.*;

/** No game or external service needed. Run this with the standalone Java compiler. */
public final class TitiAdminPolicyFixture {
    private static final UUID OP = new UUID(0, 1);
    private static final UUID OTHER_OP = new UUID(0, 2);
    private static final UUID TARGET = new UUID(0, 3);
    private static final UUID GUEST = new UUID(0, 4);

    private final Map<UUID, TitiAdminPolicy.OnlinePlayer> roster = new HashMap<>();
    private final AtomicLong now = new AtomicLong();
    private final AtomicInteger reads = new AtomicInteger();
    private final TitiAdminPolicy policy = new TitiAdminPolicy(id -> {
        reads.incrementAndGet();
        return roster.get(id);
    }, now::get);
    private final TitiAdminPolicy.Caller op = connect(OP, "Operator", true);
    private final TitiAdminPolicy.Caller other = connect(OTHER_OP, "SecondAdmin", true);
    private final TitiAdminPolicy.Caller guest = connect(GUEST, "Guest", false);

    private TitiAdminPolicyFixture() {
        connect(TARGET, "SelectedCat", false);
    }

    private TitiAdminPolicy.Caller connect(UUID id, String profile, boolean admin) {
        var connection = new Object();
        roster.put(id, new TitiAdminPolicy.OnlinePlayer(id, connection, profile, admin));
        return new TitiAdminPolicy.Caller(id, connection);
    }

    private void updateRole(TitiAdminPolicy.Caller caller, boolean admin) {
        var old = roster.get(caller.id());
        roster.put(caller.id(), new TitiAdminPolicy.OnlinePlayer(
                caller.id(), caller.authenticatedConnection(), old.profileName(), admin));
    }

    private static void is(TitiAdminPolicy.Result<?> reply, TitiAdminPolicy.Status expected) {
        if (reply.status() != expected) {
            throw new AssertionError("Expected " + expected + ", got " + reply);
        }
    }

    private static <T> T ok(TitiAdminPolicy.Result<T> reply) {
        is(reply, OK);
        return reply.value();
    }

    private static void check(boolean ok, String why) {
        if (!ok) {
            throw new AssertionError(why);
        }
    }

    private TitiAdminPolicy.SessionKey open(TitiAdminPolicy.Caller caller) {
        return ok(policy.open(caller)).session();
    }

    private TitiAdminPolicy.Preview team(TitiAdminPolicy.Caller caller, TitiAdminPolicy.SessionKey session,
                                        String slug) {
        return ok(policy.propose(caller, session, null,
                new TitiAdminPolicy.Draft(CREATE_EMPTY_IH_TEAM, slug)));
    }

    private void parsingAndPermission() {
        is(policy.open(op), DISABLED);
        check(reads.get() == 0, "disabled admin access did not read even local players");
        policy.setEnabledFromServer(true);
        is(policy.open(guest), NOT_AUTHORIZED);
        is(policy.open(new TitiAdminPolicy.Caller(OP, guest.authenticatedConnection())), NOT_AUTHORIZED);
        check(TitiAdminPolicy.parseModelDraft(Map.of("action", "create_empty_ih_team", "slug", "a_1"))
                .orElseThrow().action() == CREATE_EMPTY_IH_TEAM, "known action");
        check(TitiAdminPolicy.parseModelDraft(Map.of("action", "label_selected_player", "slug", "review"))
                .orElseThrow().action() == LABEL_SELECTED_PLAYER, "known label");
        for (String invalid : new String[]{"", "123", "Mixed", "minecraft:ops", "a/", "a\nb",
                "a b", "a\"", "a_very_long_namespace", "а"}) {
            check(TitiAdminPolicy.parseModelDraft(Map.of("action", "create_empty_ih_team", "slug", invalid))
                    .isEmpty(), "invalid slug");
        }
        check(TitiAdminPolicy.parseModelDraft(Map.of("action", "op", "slug", "guest")).isEmpty(),
                "unknown operations not accepted");
        check(TitiAdminPolicy.parseModelDraft(Map.of("action", "label_selected_player", "slug", "a",
                "target", TARGET.toString())).isEmpty(), "model cannot choose target");
        check(TitiAdminPolicy.parseModelDraft(Map.of("action", "create_empty_ih_team", "slug", 42))
                .isEmpty(), "wrong value type");
    }

    private void confirmationBinding() {
        policy.setEnabledFromServer(true);
        var key = open(op);
        var otherKey = open(other);
        var draft = team(op, key, "yard");
        check(draft.change().equals(new TitiAdminPolicy.EmptyTeam("ih_yard")), "exact empty-team preview");
        check(policy.snapshotForFixture().teamIds().isEmpty(), "a preview changed server state");
        is(policy.confirm(other, key, draft.nonce()), WRONG_SESSION);
        is(policy.confirm(other, otherKey, draft.nonce()), NO_PROPOSAL);
        is(policy.confirm(op, new TitiAdminPolicy.SessionKey(key.generation() + 1, key.nonce()),
                draft.nonce()), WRONG_SESSION);
        is(policy.confirm(op, new TitiAdminPolicy.SessionKey(key.generation(), UUID.randomUUID()),
                draft.nonce()), WRONG_SESSION);
        is(policy.confirm(op, key, UUID.randomUUID()), NO_PROPOSAL);
        check(ok(policy.confirm(op, key, draft.nonce())).equals(draft.change()), "applied change differs");
        is(policy.confirm(op, key, draft.nonce()), NO_PROPOSAL);
        check(policy.snapshotForFixture().teamIds().equals(Set.of("ih_yard")), "single created team");
        is(policy.propose(op, key, null, new TitiAdminPolicy.Draft(CREATE_EMPTY_IH_TEAM, "yard")),
                ALREADY_EXISTS);

        var first = team(op, key, "first");
        var second = team(op, key, "second");
        is(policy.confirm(op, key, first.nonce()), NO_PROPOSAL);
        ok(policy.confirm(op, key, second.nonce()));
        var abandoned = team(op, key, "closed");
        ok(policy.close(op, key));
        is(policy.confirm(op, key, abandoned.nonce()), WRONG_SESSION);
        check(!policy.snapshotForFixture().teamIds().contains("ih_closed"), "confirmed a closed session");
    }

    private void targetBinding() {
        policy.setEnabledFromServer(true);
        var key = open(op);
        var label = new TitiAdminPolicy.Draft(LABEL_SELECTED_PLAYER, "checked");
        is(policy.propose(op, key, null, label), NO_SELECTION);
        is(policy.selectOnlinePlayer(op, key, UUID.randomUUID()), TARGET_CHANGED);
        var original = ok(policy.selectOnlinePlayer(op, key, TARGET));
        var selected = ok(policy.selectOnlinePlayer(op, key, TARGET));
        is(policy.propose(op, key, original.nonce(), label), NO_SELECTION);
        var plan = ok(policy.propose(op, key, selected.nonce(), label));
        check(plan.change().equals(new TitiAdminPolicy.PlayerLabel(TARGET, "SelectedCat", null, "ih:checked")),
                "label preview includes the exact target and replacement");
        check(policy.snapshotForFixture().labels().isEmpty(), "label applied without confirmation");
        ok(policy.confirm(op, key, plan.nonce()));
        is(policy.propose(op, key, selected.nonce(), label), NO_CHANGE);
        var replacement = new TitiAdminPolicy.Draft(LABEL_SELECTED_PLAYER, "verified");
        var next = ok(policy.propose(op, key, selected.nonce(), replacement));
        check(next.change().equals(new TitiAdminPolicy.PlayerLabel(TARGET, "SelectedCat",
                "ih:checked", "ih:verified")), "previous label not shown");
        roster.remove(TARGET);
        is(policy.confirm(op, key, next.nonce()), TARGET_CHANGED);
        connect(TARGET, "SelectedCat", false);
        is(policy.confirm(op, key, next.nonce()), NO_PROPOSAL);
        is(policy.propose(op, key, selected.nonce(), replacement), TARGET_CHANGED);

        var selectionAgain = ok(policy.selectOnlinePlayer(op, key, TARGET));
        var notApplied = ok(policy.propose(op, key, selectionAgain.nonce(), replacement));
        connect(TARGET, "SelectedCat", false);
        is(policy.confirm(op, key, notApplied.nonce()), TARGET_CHANGED);
        check(policy.snapshotForFixture().labels().equals(Map.of(TARGET, "ih:checked")), "stale target changed");
        var invalidName = new UUID(0, 5);
        connect(invalidName, "User\n§cNot A Name", false);
        check(ok(policy.selectOnlinePlayer(op, key, invalidName)).name().equals(invalidName.toString()),
                "unsafe display name was not used");
    }

    private void expiryAndRevocation() {
        policy.setEnabledFromServer(true);
        var first = open(op);
        var expires = team(op, first, "lost");
        now.addAndGet(Duration.ofSeconds(30).toNanos());
        is(policy.confirm(op, first, expires.nonce()), EXPIRED);
        is(policy.confirm(op, first, expires.nonce()), NO_PROPOSAL);
        var revoked = team(op, first, "no_op");
        updateRole(op, false);
        is(policy.confirm(op, first, revoked.nonce()), NOT_AUTHORIZED);
        updateRole(op, true);
        is(policy.confirm(op, first, revoked.nonce()), WRONG_SESSION);
        var second = open(op);
        var stale = team(op, second, "not_live");
        policy.setEnabledFromServer(false);
        is(policy.confirm(op, second, stale.nonce()), DISABLED);
        policy.setEnabledFromServer(true);
        is(policy.confirm(op, second, stale.nonce()), WRONG_SESSION);

        var third = open(op);
        var superseded = team(op, third, "superseded");
        var fourth = open(op);
        is(policy.confirm(op, third, superseded.nonce()), WRONG_SESSION);
        now.addAndGet(Duration.ofMinutes(2).toNanos());
        is(policy.propose(op, fourth, null, new TitiAdminPolicy.Draft(CREATE_EMPTY_IH_TEAM, "too_late")), EXPIRED);
        check(policy.snapshotForFixture().teamIds().isEmpty(), "revocation allowed a change");
    }

    private void stateAndBounds() {
        policy.setEnabledFromServer(true);
        var a = open(op);
        var b = open(other);
        var before = team(op, a, "stale");
        var newTeam = team(other, b, "advance");
        ok(policy.confirm(other, b, newTeam.nonce()));
        is(policy.confirm(op, a, before.nonce()), STATE_CHANGED);
        is(policy.confirm(op, a, before.nonce()), NO_PROPOSAL);

        for (int i = 1; i < TitiAdminPolicy.MAX_TEAMS; ++i) {
            var next = team(op, a, "queue_" + i);
            ok(policy.confirm(op, a, next.nonce()));
        }
        is(policy.propose(op, a, null, new TitiAdminPolicy.Draft(CREATE_EMPTY_IH_TEAM, "full")), CAPACITY);

        var label = new TitiAdminPolicy.Draft(LABEL_SELECTED_PLAYER, "audit");
        for (int i = 0; i < TitiAdminPolicy.MAX_LABELS; ++i) {
            var target = new UUID(1, i);
            connect(target, "Target_" + i, false);
            var selection = ok(policy.selectOnlinePlayer(op, a, target));
            var p = ok(policy.propose(op, a, selection.nonce(), label));
            ok(policy.confirm(op, a, p.nonce()));
        }
        var over = ok(policy.selectOnlinePlayer(op, a, TARGET));
        is(policy.propose(op, a, over.nonce(), label), CAPACITY);
        check(policy.snapshotForFixture().teamIds().size() == TitiAdminPolicy.MAX_TEAMS, "team cap");
        check(policy.snapshotForFixture().labels().size() == TitiAdminPolicy.MAX_LABELS, "label cap");
    }

    public static void main(String[] args) {
        new TitiAdminPolicyFixture().parsingAndPermission();
        new TitiAdminPolicyFixture().confirmationBinding();
        new TitiAdminPolicyFixture().targetBinding();
        new TitiAdminPolicyFixture().expiryAndRevocation();
        new TitiAdminPolicyFixture().stateAndBounds();
        System.out.println("PASS: default off, strict drafts, identity and scope, exact one-use previews, expiry, revocation, online selection, stale plans, caps");
    }
}

package net.ironhorizon.titi.client;

import java.util.UUID;
import net.ironhorizon.titi.admin.TitiAdminPolicy;
import net.ironhorizon.titi.network.TitiAdminReplyPayload;
import net.ironhorizon.titi.network.TitiAdminRequestPayload;
import net.ironhorizon.titi.network.TitiAdminRequestPayload.Operation;

/** Fully deterministic operator client state; synthetic replies, no running game or provider. */
public final class TitiAdminViewFixture {
    private static final long NOW = 1_000_000_000L;
    private static final TitiAdminPolicy.Status OK = TitiAdminPolicy.Status.OK;
    private static final TitiAdminPolicy.SessionKey SESSION = new TitiAdminPolicy.SessionKey(1, id(1));

    private TitiAdminViewFixture() {}

    public static void main(String[] args) {
        var denied = new TitiAdminViewState();
        denied.open(1, NOW);
        check(denied.accept(reply(1, Operation.OPEN, TitiAdminPolicy.Status.DISABLED, null), NOW), "disabled");
        check(denied.preview(2, false, "factory", NOW) == null, "default off cannot propose");

        var team = open();
        check(team.confirm(2, NOW) == null && !TitiAdminViewState.validSlug("op other"), "no generic intent");
        var teamRequest = team.preview(2, false, "factory", NOW);
        check(teamRequest.operation() == Operation.PREVIEW_TEAM && teamRequest.nonce() == null, "typed team draft");
        var exactTeam = new TitiAdminPolicy.EmptyTeam("ih_factory");
        var preview = new TitiAdminPolicy.Preview(id(2), exactTeam, 1000);
        check(!team.accept(preview(1, Operation.PREVIEW_TEAM, SESSION, preview), NOW), "earlier request");
        check(!team.accept(preview(2, Operation.PREVIEW_TEAM,
                new TitiAdminPolicy.SessionKey(2, id(8)), preview), NOW), "another session");
        check(!team.accept(reply(2, Operation.CLOSE, OK, SESSION), NOW), "another operation");
        check(team.accept(preview(2, Operation.PREVIEW_TEAM, SESSION, preview), NOW), "exact server preview");
        check(team.preview().change().equals(exactTeam) && team.applied() == null, "no automatic apply");
        var confirmation = team.confirm(3, NOW);
        check(confirmation.operation() == Operation.CONFIRM && confirmation.nonce().equals(id(2))
                && confirmation.text().isEmpty(), "confirmation contains no replacement parameters");
        check(team.confirm(4, NOW) == null, "consume locally before send; no double click");
        check(team.accept(applied(3, exactTeam), NOW) && team.applied().equals(exactTeam), "known success");
        check(!team.accept(applied(3, exactTeam), NOW) && team.preview(4, false, "extra", NOW) == null,
                "duplicate result or apply cannot rearm");
        check(team.close(5).operation() == Operation.CLOSE, "leaving revokes verified session");

        var label = open();
        check(label.preview(2, true, "friendly", NOW) == null, "must explicitly select");
        var choose = label.selectPlayer(3, "Forest_Fox", NOW);
        check(choose.operation() == Operation.SELECT_PLAYER && choose.text().equals("Forest_Fox")
                && choose.nonce() == null, "exact online account only");
        var person = new TitiAdminPolicy.Selection(id(3), id(4), "Forest_Fox");
        check(label.accept(new TitiAdminReplyPayload(3, Operation.SELECT_PLAYER, OK, SESSION, 0,
                person, null, null), NOW), "selection");
        check(label.preview(4, true, "friendly", NOW).nonce().equals(person.nonce()), "bound selection");
        var exactLabel = new TitiAdminPolicy.PlayerLabel(person.targetId(), person.name(), "ih:prior", "ih:friendly");
        var labelPreview = new TitiAdminPolicy.Preview(id(4), exactLabel, 1000);
        check(label.accept(preview(4, Operation.PREVIEW_LABEL, SESSION, labelPreview), NOW)
                && label.preview().change().equals(exactLabel), "exact prior and new label");
        check(label.secondsLeft(NOW) == 1, "visible deadline");
        label.tick(NOW + 1_000_000_000L);
        check(label.confirm(5, NOW + 1_000_000_000L) == null && label.canEdit(), "exact expiry blocks confirmation");

        var slow = open();
        slow.preview(2, false, "factory", NOW);
        slow.accept(preview(2, Operation.PREVIEW_TEAM, SESSION, preview), NOW + 1_100_000_000L);
        check(slow.preview() == null && slow.confirm(3, NOW + 1_100_000_000L) == null,
                "network delay does not extend the advertised lifetime");

        var reject = open();
        reject.preview(2, false, "factory", NOW);
        reject.accept(preview(2, Operation.PREVIEW_TEAM, SESSION, preview), NOW);
        var cancel = reject.close(3);
        check(cancel.session().equals(SESSION) && cancel.nonce() == null
                && reject.confirm(4, NOW) == null, "reject revokes instead of confirming");
        check(!reject.accept(preview(2, Operation.PREVIEW_TEAM, SESSION, preview), NOW), "reject late reply");

        var mismatch = open();
        mismatch.preview(2, false, "factory", NOW);
        mismatch.accept(preview(2, Operation.PREVIEW_TEAM, SESSION,
                new TitiAdminPolicy.Preview(id(2), new TitiAdminPolicy.EmptyTeam("ih_other"), 1000)), NOW);
        check(mismatch.preview() == null && !mismatch.canEdit() && "invalid_reply".equals(mismatch.notice()),
                "changed server draft defaults closed");

        var unknown = open();
        unknown.preview(2, false, "factory", NOW);
        unknown.accept(preview(2, Operation.PREVIEW_TEAM, SESSION, preview), NOW);
        unknown.confirm(3, NOW);
        unknown.tick(NOW + 8_000_000_000L);
        check("confirm_unknown".equals(unknown.notice()) && unknown.applied() == null
                && unknown.preview(4, false, "factory", NOW) == null, "unknown apply is not falsely reported/retried");

        var lost = open();
        lost.preview(2, false, "factory", NOW);
        lost.accept(preview(2, Operation.PREVIEW_TEAM, SESSION, preview), NOW);
        lost.connectionUnavailable();
        check(lost.confirm(3, NOW) == null && "no_access".equals(lost.notice()), "lost role/connection");
        System.out.println("PASS: operator client state, default OFF, request/operation/session match, exact preview,"
                + " expiry, reject, one-use confirmation, no generic action or retry.");
    }

    private static TitiAdminViewState open() {
        var state = new TitiAdminViewState();
        check(!state.canEdit(), "no authority before handshake");
        check(state.open(1, NOW).operation() == Operation.OPEN, "open");
        check(state.accept(new TitiAdminReplyPayload(1, Operation.OPEN, OK, SESSION, 120_000,
                null, null, null), NOW) && state.canEdit(), "current server granted session");
        return state;
    }

    private static TitiAdminReplyPayload preview(int request, Operation op, TitiAdminPolicy.SessionKey session,
                                                  TitiAdminPolicy.Preview change) {
        return new TitiAdminReplyPayload(request, op, OK, session, 0, null, change, null);
    }

    private static TitiAdminReplyPayload reply(int request, Operation op, TitiAdminPolicy.Status status,
                                                TitiAdminPolicy.SessionKey session) {
        return new TitiAdminReplyPayload(request, op, status, session, 0, null, null, null);
    }

    private static TitiAdminReplyPayload applied(int request, TitiAdminPolicy.Change value) {
        return new TitiAdminReplyPayload(request, Operation.CONFIRM, OK, SESSION, 0, null, null, value);
    }

    private static UUID id(long low) { return new UUID(0, low); }

    private static void check(boolean value, String test) {
        if (!value) {
            throw new AssertionError(test);
        }
    }
}

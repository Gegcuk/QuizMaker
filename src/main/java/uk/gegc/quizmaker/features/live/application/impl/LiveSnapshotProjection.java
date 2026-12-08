package uk.gegc.quizmaker.features.live.application.impl;

import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.live.application.LiveMembershipAuthority;
import uk.gegc.quizmaker.features.live.application.LiveResumeService.Round;
import uk.gegc.quizmaker.features.live.application.LiveResumeService.Snapshot;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.repository.LiveResponseRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;

import java.util.UUID;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.NOT_FOUND;

/** The caller owns the transaction. Authority and the session phase stay locked through the read. */
@Component
public class LiveSnapshotProjection {
    static final int FORMAT = 1;

    private final LiveMembershipAuthority memberships;
    private final QuizLiveSourceService quizzes;
    private final LiveSessionRepository sessions;
    private final LiveRoundRepository rounds;
    private final LiveResponseRepository responses;

    LiveSnapshotProjection(LiveMembershipAuthority memberships, QuizLiveSourceService quizzes,
                           LiveSessionRepository sessions, LiveRoundRepository rounds,
                           LiveResponseRepository responses) {
        this.memberships = memberships;
        this.quizzes = quizzes;
        this.sessions = sessions;
        this.rounds = rounds;
        this.responses = responses;
    }

    AuthorizedSnapshot participant(UUID sessionId, String grant) {
        var member = memberships.lockForSnapshot(sessionId, grant);
        return new AuthorizedSnapshot(member.id(), project(sessionId, member.sessionState(), member));
    }

    AuthorizedSnapshot host(UUID quizId, UUID sessionId) {
        UUID host = quizzes.lockHost(quizId).orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
        var session = sessions.lockForHostSnapshot(quizId, sessionId, host)
                .filter(lobby -> lobby.settings().mode() == LiveSession.Mode.INDIVIDUAL)
                .orElseThrow(() -> new LiveAdmissionException(NOT_FOUND));
        return new AuthorizedSnapshot(host, project(sessionId, session.state(), null));
    }

    private Snapshot project(UUID sessionId, LiveSession.State state, LiveMembershipAuthority.SnapshotMember member) {
        if (state == LiveSession.State.CREATED) {
            return new Snapshot(FORMAT, LiveSession.CREATED_VERSION, Phase.LOBBY, null);
        }
        var progress = rounds.latest(sessionId).map(LiveRoundRepository.Transition::progress).orElse(null);
        if (progress == null) return new Snapshot(FORMAT, LiveSession.STARTED_VERSION, Phase.READY, null);
        if (progress.phase() == Phase.FINISHED && member != null) throw new LiveAdmissionException(NOT_FOUND);

        var round = progress.round();
        if (round == null || member != null && !round.openedAtOrAfter(member.admittedAt())) {
            return new Snapshot(FORMAT, progress.version(), progress.phase(), null);
        }
        Boolean answered = member == null ? null : responses.hasResponse(sessionId, member.id(), round.number());
        var visible = new Round(round.number(), progress.phase() == Phase.OPEN ? round.itemId() : null,
                round.openedAt(), round.deadline(), round.closedAt(), answered);
        return new Snapshot(FORMAT, progress.version(), progress.phase(), visible);
    }

    record AuthorizedSnapshot(UUID subject, Snapshot snapshot) { }
}

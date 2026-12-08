package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveMembershipAuthority;
import uk.gegc.quizmaker.features.live.application.LiveStandingsEvidence;
import uk.gegc.quizmaker.features.live.application.LiveStandingsService;
import uk.gegc.quizmaker.features.live.domain.model.LiveStanding;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.StandingsPolicy;
import uk.gegc.quizmaker.features.live.domain.model.LiveSessionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveStandingsException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveStandingsRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveStandingsRepository.Publication;
import uk.gegc.quizmaker.features.live.domain.repository.LiveStandingsRepository.Response;
import uk.gegc.quizmaker.features.live.domain.repository.LiveStandingsRepository.Revision;
import uk.gegc.quizmaker.features.live.domain.repository.LiveStandingsRepository.Round;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.live.application.impl.LiveStandingsProjection.digest;
import static uk.gegc.quizmaker.features.live.domain.model.LiveStandingsException.Reason.*;

@Service
public class LiveStandingsServiceImpl implements LiveStandingsService, LiveStandingsEvidence {
    private final LiveMembershipAuthority memberships;
    private final QuizLiveSourceService quizzes;
    private final LiveSessionRepository sessions;
    private final LiveStandingsRepository standings;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;

    public LiveStandingsServiceImpl(LiveMembershipAuthority memberships, QuizLiveSourceService quizzes,
                                    LiveSessionRepository sessions, LiveStandingsRepository standings,
                                    PlatformTransactionManager manager, MeterRegistry metrics) {
        this.memberships = memberships;
        this.quizzes = quizzes;
        this.sessions = sessions;
        this.standings = standings;
        this.metrics = metrics;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public Page participant(UUID session, String credential, Paging paging) {
        return execute("participant", () -> {
            memberships.lockForSnapshot(session, credential);
            var policy = standings.policy(session);
            return switch (policy) {
                case NEVER -> participantOutcome(blocked(Visibility.HIDDEN, paging), null);
                case HOST_RELEASE -> {
                    var page = standings.latestPublication(session)
                            .map(saved -> page(Visibility.RELEASED, publishedVersion(session, saved), saved.rows(), paging))
                            .orElseGet(() -> blocked(Visibility.HIDDEN, paging));
                    yield participantOutcome(page, null);
                }
                default -> {
                    var projection = projection(session);
                    yield participantOutcome(automatic(session, policy, projection, paging), projection.scoringLag(policy));
                }
            };
        });
    }

    private static Outcome<Page> participantOutcome(Page page, ScoringLag lag) {
        return new Outcome<>(page, page.visibility().name().toLowerCase(Locale.ROOT), lag);
    }

    @Override
    public HostPage host(UUID quiz, UUID session, Paging paging) {
        return execute("host", () -> {
            var policy = hostPolicy(quiz, session, false);
            if (policy == StandingsPolicy.NEVER) {
                return new Outcome<>(new HostPage(policy, false, blocked(Visibility.HIDDEN, paging)), "hidden");
            }
            var projection = projection(session);
            var rows = projection.rows(projection.rounds.size());
            var preview = page(Visibility.PREVIEW, previewVersion(session, projection, rows), rows, paging);
            boolean pending = projection.pending();
            return new Outcome<>(new HostPage(policy, pending, preview), pending ? "pending" : "preview",
                    projection.scoringLag(policy));
        });
    }

    @Override
    public String publish(UUID quiz, UUID session, UUID command, String previewVersion) {
        return execute("publish", () -> {
            var policy = hostPolicy(quiz, session, true);
            if (command == null || !versionValid(previewVersion)) throw new LiveStandingsException(INVALID);
            if (policy != StandingsPolicy.HOST_RELEASE) throw new LiveStandingsException(CONFLICT);
            var replay = standings.publication(session, command);
            if (replay.isPresent()) {
                if (!previewVersion.equals(replay.get().previewVersion())) throw new LiveStandingsException(CONFLICT);
                return new Outcome<>(publishedVersion(session, replay.get()), "replayed");
            }
            var projection = projection(session);
            var rows = projection.rows(projection.rounds.size());
            if (projection.pending() || rows.isEmpty() || !previewVersion.equals(previewVersion(session, projection, rows))) {
                throw new LiveStandingsException(CONFLICT);
            }
            long sequence = standings.latestPublication(session).map(Publication::sequence).orElse(0L) + 1;
            var publication = new Publication(sequence, previewVersion, rows);
            standings.publish(session, command, publication);
            return new Outcome<>(publishedVersion(session, publication), "published");
        });
    }

    @Override
    public void recordRevision(UUID session, UUID response, long sourceVersion, Integer earnedPoints) {
        execute("revision", () -> {
            if (session == null || response == null || sourceVersion < 1
                    || earnedPoints != null && (earnedPoints < 0 || earnedPoints > 1)) {
                throw new LiveStandingsException(INVALID);
            }
            if (sessions.lockForRoundExpiry(session).isEmpty() || !standings.hasScore(session, response)) {
                throw new LiveStandingsException(NOT_FOUND);
            }
            var candidate = new Revision(sourceVersion, earnedPoints);
            var saved = standings.revision(response, sourceVersion);
            if (saved.isPresent()) {
                if (!saved.get().equals(candidate)) throw new LiveStandingsException(CONFLICT);
                return new Outcome<>(null, "replayed");
            }
            standings.appendRevision(response, candidate);
            return new Outcome<>(null, "recorded");
        });
    }

    private StandingsPolicy hostPolicy(UUID quiz, UUID session, boolean write) {
        UUID host = quizzes.lockHost(quiz).orElseThrow(() -> new LiveStandingsException(NOT_FOUND));
        var current = write ? sessions.lockForStart(quiz, session, host).map(LiveSessionRepository.StartState::session)
                : sessions.lockForHostSnapshot(quiz, session, host);
        return current.filter(lobby -> lobby.settings().mode() == Mode.INDIVIDUAL)
                .orElseThrow(() -> new LiveStandingsException(NOT_FOUND)).settings().standingsPolicy();
    }

    private Projection projection(UUID session) {
        var rounds = standings.rounds(session);
        int firstPending = Integer.MAX_VALUE;
        long oldestPendingMicros = 0;
        var responses = standings.responses(session);
        for (var response : responses) {
            if (response.round() < 1 || response.round() > rounds.size()) throw new LiveStandingsException(UNAVAILABLE);
            if (response.score() == null) {
                firstPending = Math.min(firstPending, response.round());
                oldestPendingMicros = Math.max(oldestPendingMicros, response.pendingAgeMicros());
            }
        }
        return new Projection(session, standings.members(session), rounds, responses, firstPending, oldestPendingMicros);
    }

    private static Page automatic(UUID session, StandingsPolicy policy, Projection projection, Paging paging) {
        int through = projection.rounds.size();
        if (policy == StandingsPolicy.END_OF_ROUND) {
            if (through > 0 && projection.rounds.get(through - 1).closedAt() == null) through--;
            through = Math.min(through, projection.firstPending - 1);
        }
        if (policy == StandingsPolicy.END_OF_SESSION
                && (through == 0 || !projection.rounds.get(through - 1).finished() || projection.pending())) through = 0;
        if (through == 0) {
            boolean waiting = policy == StandingsPolicy.END_OF_SESSION || policy == StandingsPolicy.END_OF_ROUND
                    && !projection.rounds.isEmpty() && projection.rounds.get(0).closedAt() != null;
            return blocked(waiting ? Visibility.PENDING : Visibility.HIDDEN, paging);
        }
        var rows = projection.rows(through);
        return page(Visibility.RELEASED, visibleVersion(session, "release:" + through, rows), rows, paging);
    }

    private static Page blocked(Visibility visibility, Paging paging) {
        return page(visibility, null, List.of(), paging);
    }

    private static Page page(Visibility visibility, String version, List<LiveStanding> rows, Paging paging) {
        if (paging == null || paging.offset() < 0 || paging.offset() >= MAX_PARTICIPANTS
                || paging.limit() < 1 || paging.limit() > MAX_PAGE_SIZE
                || paging.version() != null && !versionValid(paging.version())
                || paging.offset() > 0 && paging.version() == null) throw new LiveStandingsException(INVALID);
        if (rows.size() > MAX_PARTICIPANTS) throw new LiveStandingsException(UNAVAILABLE);
        if (paging.version() != null && !paging.version().equals(version)) throw new LiveStandingsException(CONFLICT);
        int end = Math.min(paging.offset() + paging.limit(), rows.size());
        if (paging.offset() > end) throw new LiveStandingsException(INVALID);
        return new Page(visibility, version, end < rows.size() ? end : null, rows.subList(paging.offset(), end));
    }

    private static boolean versionValid(String version) {
        return version != null && version.matches(VERSION_PATTERN);
    }

    private static String previewVersion(UUID session, Projection projection, List<LiveStanding> rows) {
        int size = projection.rounds.size();
        long phaseVersion = size == 0 ? 0 : projection.rounds.get(size - 1).version()
                + (projection.rounds.get(size - 1).closedAt() == null ? 0 : 1);
        return visibleVersion(session, "preview:" + phaseVersion + ":" + projection.pending(), rows);
    }

    private static String publishedVersion(UUID session, Publication publication) {
        return digest("publication:" + session + ":" + publication.sequence() + ":" + publication.previewVersion());
    }

    private static String visibleVersion(UUID session, String scope, List<LiveStanding> rows) {
        // At most 500 already-mapped rows. Hidden phases and unpublished scores do not affect the public token.
        var material = new StringBuilder(scope).append(':').append(session);
        for (var row : rows) {
            material.append(':').append(row.pseudonym()).append(':').append(row.points()).append(':').append(row.tieTimeMicros());
        }
        return digest(material.toString());
    }

    private <T> T execute(String operation, Supplier<Outcome<T>> action) {
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()) throw new LiveStandingsException(UNAVAILABLE);
            var result = transaction.execute(status -> action.get());
            record(operation, result.label());
            recordScoringLag(operation, result.scoringLag());
            return result.value();
        } catch (LiveAdmissionException failure) {
            record(operation, failure.reason().name().toLowerCase(Locale.ROOT));
            throw failure;
        } catch (LiveStandingsException failure) {
            record(operation, failure.reason().name().toLowerCase(Locale.ROOT));
            throw failure;
        } catch (DataAccessException | TransactionException | LiveRoundScoringException | LiveSessionException failure) {
            record(operation, "unavailable");
            throw new LiveStandingsException(UNAVAILABLE);
        }
    }

    private void record(String operation, String outcome) {
        try {
            metrics.counter("quizmaker.live.standings", "operation", operation, "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // Metrics are secondary to the result of the committed operation.
        }
    }

    private void recordScoringLag(String operation, ScoringLag lag) {
        if (lag == null) return;
        try {
            metrics.summary("quizmaker.live.standings.scoring.lag.seconds", "operation", operation,
                    "policy", lag.policy().name().toLowerCase(Locale.ROOT), "format", "1")
                    .record(lag.micros() / 1_000_000.0);
        } catch (RuntimeException ignored) {
            // Observability is secondary to the result of the committed read.
        }
    }

    private record ScoringLag(StandingsPolicy policy, long micros) { }

    private record Outcome<T>(T value, String label, ScoringLag scoringLag) {
        Outcome(T value, String label) { this(value, label, null); }
    }

    private record Projection(UUID session, List<LiveStandingsRepository.Member> members,
                              List<Round> rounds, List<Response> responses, int firstPending, long oldestPendingMicros) {
        boolean pending() { return firstPending != Integer.MAX_VALUE; }
        ScoringLag scoringLag(StandingsPolicy policy) {
            return pending() ? new ScoringLag(policy, oldestPendingMicros) : null;
        }
        List<LiveStanding> rows(int through) { return LiveStandingsProjection.rank(session, members, rounds, responses, through); }
    }
}

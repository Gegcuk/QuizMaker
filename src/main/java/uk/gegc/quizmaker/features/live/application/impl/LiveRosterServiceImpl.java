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
import uk.gegc.quizmaker.features.live.application.LiveRosterService;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRosterException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRosterException.Reason;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.State;
import uk.gegc.quizmaker.features.live.domain.model.LiveSessionException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRosterRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRosterRepository.Member;
import uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveTeamRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static uk.gegc.quizmaker.features.live.application.impl.LiveProjectionIdentity.digest;
import static uk.gegc.quizmaker.features.live.application.impl.LiveProjectionIdentity.pseudonym;
import static uk.gegc.quizmaker.features.live.domain.model.LiveRosterException.Reason.*;

@Service
public class LiveRosterServiceImpl implements LiveRosterService {
    private static final Pattern VERSION = Pattern.compile(VERSION_PATTERN);
    private final LiveMembershipAuthority memberships;
    private final QuizLiveSourceService quizzes;
    private final LiveSessionRepository sessions;
    private final LiveRosterRepository rosters;
    private final LiveTeamRepository teams;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public LiveRosterServiceImpl(LiveMembershipAuthority memberships, QuizLiveSourceService quizzes,
                                 LiveSessionRepository sessions, LiveRosterRepository rosters, LiveTeamRepository teams,
                                 PlatformTransactionManager manager, MeterRegistry metrics) {
        this.memberships = memberships;
        this.quizzes = quizzes;
        this.sessions = sessions;
        this.rosters = rosters;
        this.teams = teams;
        this.metrics = metrics;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public HostRoster host(UUID quizId, UUID sessionId, Paging paging) {
        return read("host", () -> {
            if (quizId == null || sessionId == null) throw new LiveRosterException(INVALID);
            UUID host = quizzes.lockHost(quizId).orElseThrow(() -> new LiveRosterException(NOT_FOUND));
            var lobby = sessions.lockForHostSnapshot(quizId, sessionId, host)
                    .orElseThrow(() -> new LiveRosterException(NOT_FOUND));
            var settings = lobby.settings();
            Mode mode = settings.mode();
            var roster = evidence(sessionId, lobby.state(), mode, settings.capacity(), settings.teamCount());
            var entries = roster.members().stream()
                    .map(member -> new HostEntry(pseudonym(sessionId, member.id()), member.teamNumber()))
                    .sorted(Comparator.comparing(HostEntry::pseudonym))
                    .toList();
            Boolean locked = mode == Mode.TEAM ? roster.locked() : null;
            StringBuilder version = versionMaterial(sessionId, "host", host).append(mode).append(':').append(locked);
            entries.forEach(row -> version.append(':').append(row.pseudonym()).append(':').append(row.teamNumber()));
            return new HostRoster(mode, locked, page(paging, digest(version.toString()), entries));
        }, ignored -> "read");
    }

    @Override
    public ParticipantRoster participant(UUID sessionId, String credential, Paging paging) {
        return read("participant", () -> {
            if (sessionId == null) throw new LiveRosterException(INVALID);
            var viewer = memberships.lockForRoster(sessionId, credential);
            var roster = evidence(sessionId, viewer.state(), viewer.mode(), viewer.capacity(), viewer.teamCount());
            var own = roster.members().stream().filter(member -> member.id().equals(viewer.id())).findFirst()
                    .orElseThrow(() -> new LiveRosterException(UNAVAILABLE));
            Visibility visibility = viewer.mode() == Mode.INDIVIDUAL ? Visibility.INDIVIDUAL
                    : roster.locked() ? Visibility.TEAMMATES : Visibility.SELF;
            Integer teamNumber = visibility == Visibility.TEAMMATES ? own.teamNumber() : null;
            List<Member> visible = switch (visibility) {
                case INDIVIDUAL -> roster.members();
                case SELF -> List.of(own);
                case TEAMMATES -> roster.members().stream()
                        .filter(other -> teamNumber.equals(other.teamNumber())).toList();
            };
            var entries = visible.stream()
                    .map(member -> new ParticipantEntry(pseudonym(sessionId, member.id()), member.id().equals(viewer.id())))
                    .sorted(Comparator.comparing(ParticipantEntry::pseudonym))
                    .toList();
            StringBuilder version = versionMaterial(sessionId, "participant", viewer.id())
                    .append(visibility).append(':').append(teamNumber);
            entries.forEach(row -> version.append(':').append(row.pseudonym()).append(':').append(row.self()));
            return new ParticipantRoster(visibility, teamNumber, page(paging, digest(version.toString()), entries));
        }, roster -> roster.visibility() == Visibility.INDIVIDUAL ? "read" : "redacted");
    }

    private Evidence evidence(UUID sessionId, State state, Mode mode, int capacity, Integer teamCount) {
        if (capacity < 2 || capacity > MAX_PARTICIPANTS || (mode == Mode.TEAM) != (teamCount != null)
                || teamCount != null && (teamCount < 2 || teamCount > capacity)) {
            throw new LiveRosterException(UNAVAILABLE);
        }
        boolean locked = mode == Mode.TEAM && teams.locked(sessionId);
        if (mode == Mode.TEAM && state == State.STARTED && !locked) throw new LiveRosterException(UNAVAILABLE);
        var active = rosters.activeMembers(sessionId, mode);
        if (active.size() > capacity) throw new LiveRosterException(UNAVAILABLE);
        for (var member : active) {
            Integer number = member.teamNumber();
            if (number == null ? locked : teamCount == null || number < 1 || number > teamCount) {
                throw new LiveRosterException(UNAVAILABLE);
            }
        }
        return new Evidence(locked, active);
    }

    private static <T> Page<T> page(Paging paging, String version, List<T> entries) {
        if (paging == null || paging.offset() < 0 || paging.offset() >= MAX_PARTICIPANTS
                || paging.limit() < 1 || paging.limit() > MAX_PAGE_SIZE
                || paging.offset() > 0 && paging.version() == null
                || paging.version() != null && !VERSION.matcher(paging.version()).matches()) {
            throw new LiveRosterException(INVALID);
        }
        if (paging.version() != null && !version.equals(paging.version())) throw new LiveRosterException(CONFLICT);
        if (paging.offset() > entries.size()) throw new LiveRosterException(INVALID);
        int end = Math.min(entries.size(), paging.offset() + paging.limit());
        return new Page<>(version, end < entries.size() ? end : null, entries.subList(paging.offset(), end));
    }

    private static StringBuilder versionMaterial(UUID session, String role, UUID viewer) {
        // Only the caller's visible projection may change their pagination version.
        return new StringBuilder("roster:v1:").append(session).append(':').append(role)
                .append(':').append(viewer).append(':');
    }

    private <T> T read(String role, Supplier<T> action, Function<T, String> outcome) {
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()) throw new LiveRosterException(UNAVAILABLE);
            T result = transaction.execute(status -> action.get());
            record(role, outcome.apply(result));
            return result;
        } catch (LiveAdmissionException failure) {
            throw failure(role, switch (failure.reason()) {
                case INVALID -> INVALID;
                case UNAUTHENTICATED -> UNAUTHENTICATED;
                case NOT_FOUND -> NOT_FOUND;
                default -> UNAVAILABLE;
            });
        } catch (LiveRosterException failure) {
            throw failure(role, failure.reason());
        } catch (DataAccessException | TransactionException | LiveSessionException failure) {
            throw failure(role, UNAVAILABLE);
        }
    }

    private LiveRosterException failure(String role, Reason reason) {
        record(role, reason.name().toLowerCase(Locale.ROOT));
        return new LiveRosterException(reason);
    }

    private void record(String role, String outcome) {
        try {
            metrics.counter("quizmaker.live.roster.read", "role", role, "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // Telemetry cannot replace the read outcome.
        }
    }

    private record Evidence(boolean locked, List<Member> members) { }
}

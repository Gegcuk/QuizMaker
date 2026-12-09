package uk.gegc.quizmaker.features.live.domain.repository;

import uk.gegc.quizmaker.features.live.domain.model.LiveRoundEligibility;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScore.OpeningWindow;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.StandingsPolicy;
import uk.gegc.quizmaker.features.live.domain.model.LiveStanding;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LiveStandingsRepository {
    StandingsPolicy policy(UUID session);
    List<Member> members(UUID session);
    List<Round> rounds(UUID session);
    List<Response> responses(UUID session);
    boolean hasScore(UUID session, UUID response);
    Optional<Revision> revision(UUID response, long version);
    void appendRevision(UUID response, Revision revision);
    Optional<Publication> publication(UUID session, UUID command);
    Optional<Publication> latestPublication(UUID session);
    void publish(UUID session, UUID command, Publication publication);

    record Member(UUID id, LiveRoundEligibility eligibility, Instant endedAt, Long terminalRoundVersion) { }
    record Round(int number, long version, OpeningWindow window, Instant closedAt, boolean finished) { }
    record Response(UUID member, int round, long roundVersion, Instant acceptedAt, Fact score, Revision revision,
                    long pendingAgeMicros) { }
    record Fact(int algorithm, int configuration, int points, int possible, long fullWindow, long tieMicros) { }
    record Revision(long version, Integer points) { }
    record Publication(long sequence, String previewVersion, List<LiveStanding> rows) { }
}

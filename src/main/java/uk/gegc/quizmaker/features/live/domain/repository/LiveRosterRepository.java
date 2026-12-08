package uk.gegc.quizmaker.features.live.domain.repository;

import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;

import java.util.List;
import java.util.UUID;

public interface LiveRosterRepository {
    /** Caller holds the session lock. Returns at most 501 rows to detect excessive membership. */
    List<Member> activeMembers(UUID session, Mode mode);

    record Member(UUID id, Integer teamNumber) { }
}

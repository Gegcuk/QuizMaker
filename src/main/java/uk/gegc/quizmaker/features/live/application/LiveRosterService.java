package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;

import java.util.List;
import java.util.UUID;

public interface LiveRosterService {
    String HTTP_ENABLED = "quizmaker.live.roster.enabled";
    String VERSION_PATTERN = "^[0-9a-f]{64}$";
    String PSEUDONYM_PATTERN = "^Player [0-9a-f]{20}$";
    int MAX_PARTICIPANTS = 500;
    int MAX_PAGE_SIZE = 100;
    int DEFAULT_PAGE_SIZE = 50;

    HostRoster host(UUID quizId, UUID sessionId, Paging paging);

    ParticipantRoster participant(UUID sessionId, String credential, Paging paging);

    enum Visibility { INDIVIDUAL, SELF, TEAMMATES }

    record Paging(int offset, int limit, String version) { }

    record Page<T>(String version, Integer nextOffset, List<T> entries) {
        public Page {
            entries = List.copyOf(entries);
        }
    }

    record HostRoster(Mode mode, Boolean locked, Page<HostEntry> page) { }

    record ParticipantRoster(Visibility visibility, Integer teamNumber, Page<ParticipantEntry> page) { }

    record HostEntry(String pseudonym, Integer teamNumber) { }

    record ParticipantEntry(String pseudonym, boolean self) { }
}

package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveStanding;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.StandingsPolicy;

import java.util.List;
import java.util.UUID;

public interface LiveStandingsService {
    String HTTP_ENABLED = "quizmaker.live.standings.enabled";
    String VERSION_PATTERN = "^[0-9a-f]{64}$";
    int MAX_PAGE_SIZE = 100;
    int MAX_PARTICIPANTS = 500;

    Page participant(UUID session, String credential, Paging paging);
    HostPage host(UUID quiz, UUID session, Paging paging);
    String publish(UUID quiz, UUID session, UUID command, String previewVersion);

    enum Visibility { HIDDEN, PENDING, RELEASED, PREVIEW }
    record Paging(int offset, int limit, String version) { }
    record Page(Visibility visibility, String version, Integer nextOffset, List<LiveStanding> entries) { }
    record HostPage(StandingsPolicy policy, boolean scoringPending, Page page) { }
}

package uk.gegc.quizmaker.features.result.application;

import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Channel;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.State;

/** Internal operations. Runtime scheduling and provider activation are separate. */
public interface ResultNoticeMailService {
    void setPreference(Channel channel, boolean enabled);
    List<State> runDue(int limit);
    State manualRetry(UUID mailId);
    State reconcile(UUID mailId);
    int clearExpiredDiagnostics(int limit);
}

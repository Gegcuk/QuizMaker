package uk.gegc.quizmaker.features.live.application.impl;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LiveJoinQuotaTest {
    @Test void theSharedStoreReceivesAStableBoundedAccountKeyAndDenial() {
        var calls = new ArrayList<AuthRateLimitStore.Quota>();
        var auth = new AuthRateLimitProperties();
        auth.setKeySecret("synthetic test signing input only");
        var quota = new LiveJoinQuota((dimensions, consume) -> {
            assertThat(consume).isTrue();
            assertThat(dimensions).hasSize(1);
            calls.add(dimensions.get(0));
            return calls.size() == 2 ? 12 : 0;
        }, new LiveJoinProperties(3, 90), auth);
        UUID participant = UUID.randomUUID();

        quota.admit(participant);
        assertThatThrownBy(() -> quota.admit(participant)).isInstanceOfSatisfying(LiveAdmissionException.class,
                failure -> {
                    assertThat(failure.reason()).isEqualTo(LiveAdmissionException.Reason.RATE_LIMITED);
                    assertThat(failure.retryAfterSeconds()).isEqualTo(12);
                });
        quota.admit(UUID.randomUUID());

        assertThat(calls.get(0)).isEqualTo(calls.get(1)).isNotEqualTo(calls.get(2));
        assertThat(calls.get(0).digest()).matches("[0-9a-f]{64}").doesNotContain(participant.toString());
        assertThat(calls.get(0).dimension()).isEqualTo("live-join");
        assertThat(calls.get(0).requests()).isEqualTo(3);
        assertThat(calls.get(0).window()).isEqualTo(Duration.ofSeconds(90));
        assertThat(calls.get(0).rolling()).isTrue();
    }

    @Test void anUnavailableStoreDoesNotAdmitTheRequestOrRetainDriverDetails() {
        var auth = new AuthRateLimitProperties();
        auth.setKeySecret("synthetic test signing input only");
        var quota = new LiveJoinQuota((List<AuthRateLimitStore.Quota> dimensions, boolean consume) -> {
            throw new DataAccessResourceFailureException("private test marker");
        }, new LiveJoinProperties(3, 90), auth);
        assertThatThrownBy(() -> quota.admit(UUID.randomUUID())).isInstanceOfSatisfying(LiveAdmissionException.class,
                failure -> {
                    assertThat(failure.reason()).isEqualTo(LiveAdmissionException.Reason.UNAVAILABLE);
                    assertThat(failure).hasNoCause().hasMessage("UNAVAILABLE");
                });
    }
}

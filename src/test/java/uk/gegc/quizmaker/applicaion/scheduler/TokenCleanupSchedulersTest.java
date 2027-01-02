package uk.gegc.quizmaker.applicaion.scheduler;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import uk.gegc.quizmaker.features.auth.domain.repository.EmailVerificationTokenRepository;
import uk.gegc.quizmaker.features.auth.domain.repository.PasswordResetTokenRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class TokenCleanupSchedulersTest {

    @Test
    void verificationCleanupUsesTheInjectedUtcClockAsItsExpiryCutoff() {
        var repository = mock(EmailVerificationTokenRepository.class);
        var clock = Clock.fixed(Instant.parse("2026-10-15T16:23:45Z"), ZoneOffset.UTC);

        new EmailVerificationTokenCleanupScheduler(repository, clock).purgeExpiredTokens();

        verify(repository).deleteExpiredTokens(LocalDateTime.of(2026, 10, 15, 16, 23, 45));
    }

    @Test
    void passwordResetCleanupUsesTheCurrentTimeAtInvocation() {
        var repository = mock(PasswordResetTokenRepository.class);
        var scheduler = new TokenCleanupScheduler(repository);
        var cutoff = ArgumentCaptor.forClass(LocalDateTime.class);

        var before = LocalDateTime.now();
        scheduler.purgeExpiredTokens();
        var after = LocalDateTime.now();

        verify(repository).deleteExpiredTokens(cutoff.capture());
        assertThat(cutoff.getValue()).isBetween(before, after);
    }
}

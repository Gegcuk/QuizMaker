package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.time.Clock;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.application.LegacyGuestPracticeLink;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.EntryMode;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Family;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.require;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcLegacyGuestPracticeLink implements LegacyGuestPracticeLink {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public JdbcLegacyGuestPracticeLink(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override public Evidence lock(UUID linkId, Resource practice) {
        require(linkId != null && practice != null && practice.family() == Family.PRACTICE, DENIED);
        try {
            var evidence = jdbc.query("""
                    SELECT one_time, expires_at FROM share_links
                    WHERE id=UUID_TO_BIN(?) AND quiz_id=UUID_TO_BIN(?) AND revoked_at IS NULL
                      AND BINARY scope IN ('QUIZ_VIEW','QUIZ_ATTEMPT_START')
                    FOR SHARE
                    """, (row, index) -> {
                var expiry = row.getTimestamp("expires_at");
                var mode = row.getBoolean("one_time") ? EntryMode.PRACTICE_ONE_TIME : EntryMode.PRACTICE_SHARED;
                return new Evidence(linkId, practice, mode, expiry == null ? null : expiry.toInstant());
            }, PrivateSqlText.of(linkId.toString()), PrivateSqlText.of(practice.id().toString())).stream().findFirst()
                    .orElseThrow(() -> new GuestAccessException(DENIED));
            require(evidence.legacyExpiresAt() == null || clock.instant().isBefore(evidence.legacyExpiresAt()), DENIED);
            return evidence;
        } catch (DataAccessException failure) {
            throw new GuestAccessException(UNAVAILABLE);
        }
    }
}

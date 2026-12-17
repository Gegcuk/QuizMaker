package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionTiming;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionTimingRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException.require;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcSectionTimingRepository implements SectionTimingRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcSectionTimingRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public Optional<SectionTiming> findOpen(UUID attemptId) {
        return find(attemptId, "open_attempt_id=UUID_TO_BIN(:attempt)", Map.of("attempt", attemptId.toString()));
    }

    @Override public Optional<SectionTiming> findRetired(UUID attemptId, UUID sectionId) {
        return find(attemptId, "attempt_id=UUID_TO_BIN(:attempt) AND section_id=UUID_TO_BIN(:section) AND is_open=FALSE",
                Map.of("attempt", attemptId.toString(), "section", sectionId.toString()));
    }

    private Optional<SectionTiming> find(UUID attemptId, String filter, Map<String, Object> parameters) {
        try {
            return jdbc.query("""
                    SELECT BIN_TO_UUID(form_id) AS form_id, BIN_TO_UUID(section_id) AS section_id,
                           timing_version, BIN_TO_UUID(event_id) AS event_id, eligible_at, break_ends_at, starts_at, deadline
                    FROM attempt_section_timing WHERE
                    """ + filter, parameters, (row, index) -> {
                var breakEndsAt = row.getObject("break_ends_at", LocalDateTime.class);
                return new SectionTiming(row.getInt("timing_version"), attemptId, UUID.fromString(row.getString("form_id")),
                        UUID.fromString(row.getString("section_id")), UUID.fromString(row.getString("event_id")),
                        row.getObject("eligible_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        breakEndsAt == null ? null : breakEndsAt.toInstant(ZoneOffset.UTC),
                        row.getObject("starts_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        row.getObject("deadline", LocalDateTime.class).toInstant(ZoneOffset.UTC));
            }).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public void insert(SectionTiming timer) {
        update("""
                INSERT INTO attempt_section_timing
                    (attempt_id, form_id, section_id, timing_version, event_id, eligible_at, break_ends_at, starts_at, deadline)
                VALUES (UUID_TO_BIN(:attempt), UUID_TO_BIN(:form), UUID_TO_BIN(:section), :version, UUID_TO_BIN(:event),
                    :eligible, :breakEnd, :start, :deadline)
                """, identity(timer).addValue("form", timer.formId().toString()).addValue("version", timer.version())
                .addValue("eligible", utc(timer.eligibleAt())).addValue("breakEnd", utc(timer.breakEndsAt()))
                .addValue("start", utc(timer.startsAt())).addValue("deadline", utc(timer.deadline())));
    }

    @Override public void startEarly(SectionTiming scheduled, SectionTiming started) {
        update("""
                UPDATE attempt_section_timing SET starts_at=:start, deadline=:deadline
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND section_id=UUID_TO_BIN(:section)
                  AND event_id=UUID_TO_BIN(:event) AND is_open AND starts_at=break_ends_at AND starts_at>:start
                """, identity(scheduled).addValue("start", utc(started.startsAt())).addValue("deadline", utc(started.deadline())));
    }

    @Override public void retire(SectionTiming timer) {
        update("""
                UPDATE attempt_section_timing SET is_open=FALSE
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND section_id=UUID_TO_BIN(:section) AND event_id=UUID_TO_BIN(:event) AND is_open
                """, identity(timer));
    }

    private void update(String statement, MapSqlParameterSource parameters) {
        try {
            require(jdbc.update(statement, parameters) == 1, CORRUPT);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static MapSqlParameterSource identity(SectionTiming timer) {
        return new MapSqlParameterSource("attempt", timer.attemptId().toString())
                .addValue("section", timer.sectionId().toString()).addValue("event", timer.eventId().toString());
    }

    private static LocalDateTime utc(Instant time) {
        return time == null ? null : LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }
}

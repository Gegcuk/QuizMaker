package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Phase;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Step;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Transition;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionProgressRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcSectionProgressRepository implements SectionProgressRepository {
    private static final String SELECT = """
            SELECT BIN_TO_UUID(command_id) AS command_id, BIN_TO_UUID(form_id) AS form_id,
                   BIN_TO_UUID(section_id) AS section_id, transition_kind, section_version, phase,
                   closed_count, effective_at
            FROM attempt_section_step WHERE attempt_id=UUID_TO_BIN(:attempt)
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcSectionProgressRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Optional<Step> latest(UUID attemptId) {
        return find(attemptId, " ORDER BY section_version DESC LIMIT 1", Map.of("attempt", attemptId.toString()));
    }

    @Override public Optional<Step> byVersion(UUID attemptId, long version) {
        return find(attemptId, " AND section_version=:version", Map.of("attempt", attemptId.toString(), "version", version));
    }

    @Override public Optional<Step> byCommand(UUID attemptId, UUID commandId) {
        return find(attemptId, " AND command_id=UUID_TO_BIN(:command)",
                Map.of("attempt", attemptId.toString(), "command", commandId.toString()));
    }

    @Override public List<Step> history(UUID attemptId, int limit) {
        return read(attemptId, " ORDER BY section_version LIMIT :limit",
                Map.of("attempt", attemptId.toString(), "limit", limit));
    }

    private Optional<Step> find(UUID attemptId, String predicate, Map<String, ?> parameters) {
        return read(attemptId, predicate, parameters).stream().findFirst();
    }

    private List<Step> read(UUID attemptId, String predicate, Map<String, ?> parameters) {
        try {
            return jdbc.query(SELECT + predicate, parameters, (row, index) -> new Step(
                    UUID.fromString(row.getString("command_id")), attemptId, UUID.fromString(row.getString("form_id")),
                    UUID.fromString(row.getString("section_id")), Transition.valueOf(row.getString("transition_kind")),
                    new SectionProgress(row.getLong("section_version"), row.getInt("closed_count"),
                            Phase.valueOf(row.getString("phase"))),
                    row.getObject("effective_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public void append(Step step) {
        var state = step.progress();
        try {
            jdbc.update("""
                    INSERT INTO attempt_section_step
                        (attempt_id,section_version,command_id,form_id,section_id,transition_kind,phase,closed_count,effective_at)
                    VALUES (UUID_TO_BIN(:attempt),:version,UUID_TO_BIN(:command),UUID_TO_BIN(:form),UUID_TO_BIN(:section),
                        :transition,:phase,:closed,:effective)
                    """, Map.of("attempt", step.attemptId().toString(), "version", state.version(),
                    "command", step.commandId().toString(), "form", step.formId().toString(),
                    "section", step.sectionId().toString(), "transition", step.transition().name(),
                    "phase", state.phase().name(), "closed", state.closedCount(),
                    "effective", LocalDateTime.ofInstant(step.effectiveAt(), ZoneOffset.UTC)));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}

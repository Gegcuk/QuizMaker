package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveHistory;
import uk.gegc.quizmaker.features.attempt.domain.repository.AdaptiveFormRepository;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAdaptiveFormRepository implements AdaptiveFormRepository {
    private final JdbcTemplate sql;
    public JdbcAdaptiveFormRepository(JdbcTemplate sql) { this.sql = sql; }

    @Override public void create(UUID formId, UUID revisionId, UUID configurationId, Set<UUID> excludedAtStart) {
        var form = PrivateSqlText.of(formId.toString());
        var revision = PrivateSqlText.of(revisionId.toString());
        try {
            // Only a fresh empty form. Never adopt an existing fixed or Branching form.
            sql.update("""
                    INSERT INTO attempt_form(id,schema_version,quiz_revision_id,item_count)
                    VALUES(UUID_TO_BIN(?),1,UUID_TO_BIN(?),0)
                    """, form, revision);
            sql.update("""
                    INSERT INTO attempt_adaptive_configurations(form_id,quiz_revision_id,configuration_id)
                    VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?))
                    """, form, revision, PrivateSqlText.of(configurationId.toString()));
            var sorted = excludedAtStart.stream().sorted().toList();
            sql.update("""
                    INSERT INTO attempt_adaptive_admission(form_id,excluded_at_start,head_digest)
                    VALUES(UUID_TO_BIN(?),?,UNHEX(?))
                    """, form, PrivateSqlText.of(AdaptiveHistory.encode(sorted)),
                    PrivateSqlText.of(AdaptiveHistory.initial(formId, revisionId, configurationId, sorted)));
        } catch (DuplicateKeyException conflict) {
            throw new PublicationException(PublicationException.Reason.COMMAND_CONFLICT);
        } catch (DataAccessException failure) { throw PublicationException.persistenceUnavailable(failure); }
    }

    @Override public Optional<UUID> configuration(UUID quizId, UUID formId, UUID revisionId) {
        try {
            return sql.query("""
                    SELECT BIN_TO_UUID(a.configuration_id)
                    FROM attempt_form f JOIN quiz_revisions q ON q.id=f.quiz_revision_id
                    LEFT JOIN attempt_adaptive_configurations a ON a.form_id=f.id
                    WHERE f.id=UUID_TO_BIN(?) AND f.quiz_revision_id=UUID_TO_BIN(?) AND q.quiz_id=UUID_TO_BIN(?)
                    """, (row, n) -> Optional.ofNullable(row.getString(1)).map(UUID::fromString),
                    PrivateSqlText.of(formId.toString()), PrivateSqlText.of(revisionId.toString()),
                    PrivateSqlText.of(quizId.toString())).stream().findFirst()
                    .orElseThrow(() -> new PublicationException(PublicationException.Reason.INVALID_RETAINED_REVISION));
        } catch (DataAccessException failure) { throw PublicationException.persistenceUnavailable(failure); }
    }
}

package uk.gegc.quizmaker.features.attempt.domain.model.subject;

import jakarta.persistence.*;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.Immutable;
import uk.gegc.quizmaker.features.user.domain.model.User;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Read-only schema mapping: production validation and Hibernate-managed test schemas must know
 * the retained user FK. Runtime writes/reads belong to AttemptSubjectService's JDBC store.
 * No setters, cascade, entity repository or serialization path creates a second writer.
 */
@Entity
@Immutable
@Table(name = "attempt_participant_subject", indexes = {
        @Index(name = "ix_attempt_subject_user", columnList = "user_id,attempt_id", unique = true),
        @Index(name = "ix_attempt_guest_expiry", columnList = "subject_type,guest_admission_expires_at,attempt_id"),
        @Index(name = "ix_guest_binding_page",
                columnList = "guest_resource_family,guest_resource_id,guest_publication_id,attempt_id")
})
@Check(constraints = """
        schema_version = 1 AND (
            (((CAST(subject_type AS BINARY) = CAST('AUTHENTICATED_USER' AS BINARY) AND user_id IS NOT NULL)
                OR (CAST(subject_type AS BINARY) = CAST('RETIRED_GUEST' AS BINARY) AND user_id IS NULL))
                AND guest_subject_id IS NULL AND guest_entry_id IS NULL AND guest_resource_family IS NULL
                AND guest_resource_id IS NULL AND guest_publication_id IS NULL AND guest_admission_expires_at IS NULL)
            OR
            (CAST(subject_type AS BINARY) = CAST('CAPABILITY_GUEST' AS BINARY) AND user_id IS NULL
                AND guest_subject_id IS NOT NULL AND guest_entry_id IS NOT NULL
                AND guest_resource_family IS NOT NULL
                AND CAST(guest_resource_family AS BINARY) IN (CAST('PRACTICE' AS BINARY), CAST('EXAM' AS BINARY))
                AND guest_resource_id IS NOT NULL AND guest_publication_id IS NOT NULL AND guest_admission_expires_at IS NOT NULL)
        )
        """)
public class AttemptSubjectEntity {
    @Id
    @Column(name = "attempt_id", nullable = false, updatable = false)
    private UUID attemptId;

    @Column(name = "schema_version", nullable = false, updatable = false)
    private short schemaVersion;

    @Column(name = "subject_type", length = 32, nullable = false, updatable = false)
    private String subjectType;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", updatable = false,
            foreignKey = @ForeignKey(name = "fk_attempt_subject_user"))
    private User user;

    @Column(name = "guest_subject_id", updatable = false)
    private UUID guestSubjectId;

    @Column(name = "guest_entry_id", updatable = false)
    private UUID guestEntryId;

    @Column(name = "guest_resource_family", length = 8, updatable = false)
    private String guestResourceFamily;

    @Column(name = "guest_resource_id", updatable = false)
    private UUID guestResourceId;

    @Column(name = "guest_publication_id", updatable = false)
    private UUID guestPublicationId;

    @Column(name = "guest_admission_expires_at", updatable = false)
    private LocalDateTime guestAdmissionExpiresAt;

    protected AttemptSubjectEntity() { }
}

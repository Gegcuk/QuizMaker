package uk.gegc.quizmaker.features.question.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.EqualsAndHashCode;
import org.hibernate.annotations.Immutable;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/** Authoring projections read the committed command evidence that the JDBC copy boundary writes. */
@Entity
@Immutable
@Table(name = "question_copy_commands", uniqueConstraints = @UniqueConstraint(columnNames = "copy_id"))
public class QuestionCopyCommandRecord {

    @EmbeddedId
    private Key key;

    @Column(name = "quiz_id", nullable = false)
    private UUID quizId;

    @Column(name = "question_id", nullable = false)
    private UUID questionId;

    @Column(name = "recipient_id", nullable = false)
    private UUID recipientId;

    @Column(name = "operation", nullable = false, length = 8)
    private String operation;

    @Column(name = "completed", nullable = false)
    private boolean completed;

    @Column(name = "copy_id")
    private UUID copyId;

    @Column(name = "source_revision_id")
    private UUID sourceRevisionId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected QuestionCopyCommandRecord() { }

    @Embeddable
    @EqualsAndHashCode
    public static class Key implements Serializable {
        @Column(name = "actor_id", nullable = false)
        private UUID actorId;

        @Column(name = "command_id", nullable = false)
        private UUID commandId;

        protected Key() { }
    }
}

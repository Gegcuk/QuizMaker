package uk.gegc.quizmaker.features.question.domain.model;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Table;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.*;
import org.hibernate.type.SqlTypes;
import uk.gegc.quizmaker.features.quiz.domain.model.Quiz;
import uk.gegc.quizmaker.features.tag.domain.model.Tag;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "questions")
@SQLDelete(sql = "UPDATE questions SET is_deleted = true, deleted_at = CURRENT_TIMESTAMP WHERE id = ?")
@SQLRestriction("is_deleted = false")
public class Question {

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 50)
    QuestionType type;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "difficulty", nullable = false, length = 20)
    private Difficulty difficulty;

    @Setter(lombok.AccessLevel.NONE)
    @Column(name = "difficulty_scale_version", length = 32)
    private String difficultyScaleVersion;

    @Setter(lombok.AccessLevel.NONE)
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "difficulty_grade", columnDefinition = "TINYINT UNSIGNED")
    private Integer difficultyGrade;

    public DifficultyLevel recordedDifficulty() {
        return DifficultyLevel.stored(difficulty, difficultyScaleVersion, difficultyGrade);
    }

    public void recordDifficulty(DifficultyLevel level) {
        difficulty = level.legacyProjection();
        difficultyScaleVersion = level.scaleVersion();
        difficultyGrade = level.grade();
    }

    public void applyLegacyDifficulty(Difficulty requested) {
        if (requested == null || requested == difficulty) return;
        if (recordedDifficulty() == null) difficulty = requested;
        else recordDifficulty(DifficultyLevel.fromLegacy(requested));
    }

    @Column(name = "question", nullable = false, length = 1000)
    private String questionText;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "content", columnDefinition = "json", nullable = false)
    private String content;

    @Column(name = "hint", length = 500)
    private String hint;

    @Column(name = "explanation", length = 2000)
    private String explanation;

    @Column(name = "attachment_url", length = 2048)
    private String attachmentUrl;

    @Column(name = "attachment_asset_id")
    private UUID attachmentAssetId;

    /** Server-established source authority; membership changes never transfer this right. */
    @Setter(lombok.AccessLevel.NONE)
    @Column(name = "source_owner_id", updatable = false)
    private UUID sourceOwnerId;

    // A lazy collection avoids an extra existence lookup per question on ordinary JPA reads.
    @Getter(lombok.AccessLevel.NONE)
    @Setter(lombok.AccessLevel.NONE)
    @OneToMany(mappedBy = "question", fetch = FetchType.LAZY, cascade = {CascadeType.PERSIST, CascadeType.MERGE})
    private List<QuestionSourceAuthority> sourceAuthorities = new ArrayList<>();

    public void establishSourceOwner(UUID ownerId) {
        if (sourceOwnerId != null || createdAt != null)
            throw new IllegalStateException("Existing question source authority cannot be reassigned");
        sourceOwnerId = java.util.Objects.requireNonNull(ownerId);
        sourceAuthorities.add(new QuestionSourceAuthority(this, ownerId));
    }

    @CreationTimestamp
    @Column(name = "created_at", updatable = false, nullable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "is_deleted", nullable = false, columnDefinition = "boolean default false")
    private Boolean isDeleted = false;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @ManyToMany(
            fetch = FetchType.LAZY,
            cascade = {CascadeType.PERSIST, CascadeType.MERGE}
    )
    @JoinTable(
            name = "quiz_questions",
            joinColumns = @JoinColumn(name = "question_id", nullable = false),
            inverseJoinColumns = @JoinColumn(name = "quiz_id", nullable = false)
    )
    private List<Quiz> quizId = new ArrayList<>();

    @ManyToMany(
            fetch = FetchType.LAZY,
            cascade = {CascadeType.PERSIST, CascadeType.MERGE}
    )
    @JoinTable(
            name = "question_tags",
            joinColumns = @JoinColumn(name = "question_id", nullable = false),
            inverseJoinColumns = @JoinColumn(name = "tag_id", nullable = false)
    )
    private List<Tag> tags = new ArrayList<>();

    @PrePersist
    public void prePersist() {
        if (isDeleted == null) {
            isDeleted = false;
        }
    }

    @PreRemove
    private void onSoftDelete() {
        this.isDeleted = true;
        this.deletedAt = Instant.now();
    }
}

package uk.gegc.quizmaker.features.attempt.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.UUID;

/** Server-selected launch evidence for one prepared sectioned publication. */
@ConfigurationProperties("quizmaker.attempts.sectioned-start")
public record SectionedStartProperties(boolean enabled, UUID quizId, UUID flatRevisionId, long publicationVersion,
                                      UUID structuredRevisionId, UUID sectionPolicyId) {
    public SectionedStartProperties {
        if (enabled && (quizId == null || flatRevisionId == null || publicationVersion < 1
                || structuredRevisionId == null || flatRevisionId.equals(structuredRevisionId)
                || sectionPolicyId == null)) {
            throw new IllegalArgumentException("Sectioned start requires a complete publication reference");
        }
    }

    @Override public String toString() { return "SectionedStartProperties[redacted]"; }
}

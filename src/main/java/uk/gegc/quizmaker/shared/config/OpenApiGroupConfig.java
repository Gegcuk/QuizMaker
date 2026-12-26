package uk.gegc.quizmaker.shared.config;

import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import uk.gegc.quizmaker.features.assignment.api.AssignmentAccommodationController;
import uk.gegc.quizmaker.features.assignment.api.AssignmentDraftController;
import uk.gegc.quizmaker.features.recording.api.RecordingStatusController;
import uk.gegc.quizmaker.features.recording.api.RecordingUploadController;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService;

/**
 * Configuration for API documentation groups.
 * 
 * This provides a cleaner, more maintainable alternative to defining groups
 * in application.properties. Each group can be defined as a Spring Bean with
 * clear structure and IDE support.
 */
@Configuration
public class OpenApiGroupConfig {

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "quizmaker.learning.sessions-enabled", havingValue = "true")
    public GroupedOpenApi learningGroup() {
        return GroupedOpenApi.builder().group("learning").pathsToMatch("/api/v1/learning/**")
                .addOpenApiCustomizer(new uk.gegc.quizmaker.features.learning.api.LearningContractsOpenApiCustomizer()).build();
    }

    @Bean
    public org.springdoc.core.customizers.GlobalOpenApiCustomizer questionContractsOpenApiCustomizer() {
        return new uk.gegc.quizmaker.features.question.api.QuestionContractsOpenApiCustomizer();
    }

    @Bean
    public GroupedOpenApi flashcardsGroup() {
        return GroupedOpenApi.builder().group("flashcards").displayName("Private Flashcards")
                .pathsToMatch("/api/v1/flashcards/**").build();
    }

    @Bean
    public GroupedOpenApi authGroup() {
        return GroupedOpenApi.builder()
                .group("auth")
                .displayName("Authentication & Users")
                .pathsToMatch("/api/v1/auth/**", "/api/v1/users/**")
                .build();
    }

    @Bean
    public org.springdoc.core.customizers.GlobalOpenApiCustomizer generationUploadContract() {
        return new uk.gegc.quizmaker.features.quiz.api.GenerationUploadOpenApiCustomizer();
    }

    @Bean
    public GroupedOpenApi quizzesGroup() {
        return GroupedOpenApi.builder()
                .group("quizzes")
                .displayName("Quizzes")
                .pathsToMatch(
                    "/api/v1/quizzes/**",
                    "/api/v1/quiz-groups/**",
                    "/api/v1/tags/**",
                    "/api/v1/categories/**",
                    "/api/v1/share-links/**"
                )
                .build();
    }

    @Bean
    public GroupedOpenApi questionsGroup() {
        return GroupedOpenApi.builder()
                .group("questions")
                .displayName("Questions")
                .pathsToMatch("/api/v1/questions/**")
                .build();
    }

    @Bean
    public GroupedOpenApi attemptsGroup() {
        return GroupedOpenApi.builder()
                .group("attempts")
                .displayName("Quiz Attempts & Scoring")
                .pathsToMatch("/api/v1/attempts/**")
                .build();
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = AssignmentDraftController.ENABLED_PROPERTY,
            havingValue = "true")
    public GroupedOpenApi assignmentsGroup() {
        return GroupedOpenApi.builder()
                .group("assignments")
                .displayName("Assignments")
                .pathsToMatch("/api/v1/assignments/**")
                .pathsToExclude("/api/v1/assignments/*/accommodation-grants", "/api/v1/assignments/*/accommodation-grants/**")
                .build();
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = {AssignmentDraftController.ENABLED_PROPERTY,
            AssignmentAccommodationController.ENABLED_PROPERTY}, havingValue = "true")
    public GroupedOpenApi accommodationsGroup() {
        return GroupedOpenApi.builder()
                .group("accommodations")
                .displayName("Exam Accommodations")
                .pathsToMatch("/api/v1/assignments/*/accommodation-grants", "/api/v1/assignments/*/accommodation-grants/**")
                .build();
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "quizmaker.attempts.ungraded-participant-enabled", havingValue = "true")
    public org.springdoc.core.customizers.GlobalOpenApiCustomizer ungradedParticipantOpenApi() {
        return new uk.gegc.quizmaker.features.attempt.api.UngradedParticipantOpenApi();
    }

    @Bean
    public GroupedOpenApi policyDrivenAttemptsGroup() {
        return GroupedOpenApi.builder()
                .group("attempts-v2")
                .displayName("Policy-driven Attempts")
                .pathsToMatch("/api/v2/attempts/**")
                .pathsToExclude(uk.gegc.quizmaker.features.attempt.api.OfflineDraftReplayController.PATH,
                        uk.gegc.quizmaker.features.attempt.api.OfflineFinalReplayController.PATH)
                .build();
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnExpression(
            "${" + uk.gegc.quizmaker.features.attempt.config.OfflineDraftReplayProperties.ENABLED + ":false} or ${"
                    + uk.gegc.quizmaker.features.attempt.config.OfflineFinalReplayProperties.ENABLED + ":false}")
    public GroupedOpenApi offlinePracticeGroup() {
        return GroupedOpenApi.builder().group("offline").displayName("Offline Practice")
                .pathsToMatch(uk.gegc.quizmaker.features.attempt.api.OfflineDraftReplayController.PATH,
                        uk.gegc.quizmaker.features.attempt.api.OfflineFinalReplayController.PATH).build();
    }

    @Bean
    @ConditionalOnProperty(name = uk.gegc.quizmaker.features.live.config.LiveJoinProperties.ENABLED, havingValue = "true")
    public GroupedOpenApi liveGroup() {
        return GroupedOpenApi.builder().group("live").displayName("Live Quiz")
                .pathsToMatch(uk.gegc.quizmaker.features.live.api.LiveAdmissionController.PREFIX + "/**")
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = uk.gegc.quizmaker.features.live.application.LiveResponseService.HTTP_ENABLED, havingValue = "true")
    public org.springdoc.core.customizers.GlobalOpenApiCustomizer liveResponseOpenApi() {
        return new uk.gegc.quizmaker.features.live.api.LiveResponseOpenApi();
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
            name = uk.gegc.quizmaker.features.attempt.config.OfflineFinalReplayProperties.ENABLED, havingValue = "true")
    public org.springdoc.core.customizers.GlobalOpenApiCustomizer offlineFinalReplayOpenApi() {
        return new uk.gegc.quizmaker.features.attempt.api.OfflineFinalReplayOpenApi();
    }

    @Bean
    public GroupedOpenApi repetitionGroup() {
        return GroupedOpenApi.builder()
                .group("repetition")
                .displayName("Repetition")
                .pathsToMatch("/api/v1/repetition/**")
                .build();
    }

    @Bean
    public GroupedOpenApi documentsGroup() {
        return GroupedOpenApi.builder()
                .group("documents")
                .displayName("Document Processing")
                .pathsToMatch("/api/v1/documentProcess/**", "/api/documents/**")
                .build();
    }

    @Bean
    public GroupedOpenApi billingGroup() {
        return GroupedOpenApi.builder()
                .group("billing")
                .displayName("Billing & Payments")
                .pathsToMatch("/api/v1/billing/**")
                .build();
    }

    @Bean
    public GroupedOpenApi articlesGroup() {
        return GroupedOpenApi.builder()
                .group("articles")
                .displayName("Articles")
                .pathsToMatch("/api/v1/articles/**")
                .build();
    }

    @Bean
    public GroupedOpenApi seoGroup() {
        return GroupedOpenApi.builder()
                .group("seo")
                .displayName("SEO & Sitemaps")
                .pathsToMatch("/sitemap.xml", "/sitemap_articles.xml", "/robots.txt")
                .build();
    }

    @Bean
    public GroupedOpenApi bugReportsGroup() {
        return GroupedOpenApi.builder()
                .group("bug-reports")
                .displayName("Bug Reports")
                .pathsToMatch("/api/v1/bug-reports/**", "/api/v1/admin/bug-reports/**")
                .build();
    }

    @Bean
    public GroupedOpenApi mediaGroup(@org.springframework.beans.factory.annotation.Value("${"
            + RecordingStatusService.ENABLED + ":false}") String recordingStatusEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + RecordingUploadController.ENABLED + ":false}") String recordingUploadEnabled) {
        var paths = new java.util.ArrayList<String>();
        paths.add("/api/v1/media/**");
        if ("true".equalsIgnoreCase(recordingUploadEnabled)) paths.add(RecordingUploadController.PATH);
        if ("true".equalsIgnoreCase(recordingStatusEnabled)) paths.add(RecordingStatusController.PATH);
        return GroupedOpenApi.builder()
                .group("media")
                .displayName("Media Library")
                .pathsToMatch(paths.toArray(String[]::new))
                .build();
    }

    @Bean
    public GroupedOpenApi adminGroup() {
        return GroupedOpenApi.builder()
                .group("admin")
                .displayName("Administration")
                .pathsToMatch("/api/v1/admin/**", "/api/v1/health")
                .build();
    }
}

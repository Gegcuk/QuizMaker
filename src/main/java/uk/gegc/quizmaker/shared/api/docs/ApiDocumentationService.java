package uk.gegc.quizmaker.shared.api.docs;

import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.assignment.api.AssignmentAccommodationController;
import uk.gegc.quizmaker.features.assignment.api.AssignmentDraftController;
import uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController;
import uk.gegc.quizmaker.features.attempt.config.OfflineDraftReplayProperties;
import uk.gegc.quizmaker.features.attempt.config.OfflineFinalReplayProperties;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.application.LiveMembershipService;
import uk.gegc.quizmaker.features.live.application.LiveResponseService;
import uk.gegc.quizmaker.features.recording.api.RecordingUploadController;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService;
import uk.gegc.quizmaker.shared.api.dto.ApiGroupSummary;
import uk.gegc.quizmaker.shared.api.dto.ApiSummary;

import java.util.List;

/**
 * Central place to describe the API documentation structure so we can reuse the
 * same metadata for both the JSON discovery endpoint and the human landing page.
 */
@Component
public class ApiDocumentationService {

    private static final String API_VERSION = "v1";
    private static final String BASE_URL = "/api/v1";
    private static final String FULL_SPEC_URL = "/v3/api-docs";
    private static final String FULL_DOCS_URL = "/swagger-ui/index.html";

    private static final List<ApiGroupSummary> GROUPS = List.of(
            ApiGroupSummary.of(
                    "auth",
                    "Authentication & Users",
                    "User authentication, registration, two-factor setup, and profile endpoints",
                    "🔐",
                    24
            ),
            ApiGroupSummary.of(
                    "quizzes",
                    "Quizzes",
                    "Create and manage quizzes, publish revisions, and manage tags, categories, and share links",
                    "📝",
                    122
            ),
            ApiGroupSummary.of(
                    "flashcards",
                    "Private Flashcards",
                    "Author private decks and immutable card revisions",
                    "📚",
                    13
            ),
            ApiGroupSummary.of(
                    "questions",
                    "Questions",
                    "Create and manage questions, question types, and content schemas",
                    "❓",
                    18
            ),
            ApiGroupSummary.of(
                    "attempts",
                    "Quiz Attempts & Scoring",
                    "Lifecycle of quiz attempts, scoring, and participant progress tracking",
                    "🎯",
                    36
            ),
            ApiGroupSummary.of(
                    "attempts-v2",
                    "Policy-driven Attempts",
                    "Saved forms, participant views and commands for policy-driven attempts; separately gated",
                    "🎯",
                    10
            ),
            ApiGroupSummary.of(
                    "documents",
                    "Document Processing",
                    "Document ingestion, parsing, AI analysis, and transcript retrieval",
                    "📄",
                    34
            ),
            ApiGroupSummary.of(
                    "billing",
                    "Billing & Payments",
                    "Billing configuration, balances, Stripe webhooks, and purchase flows",
                    "💳",
                    27
            ),
            ApiGroupSummary.of(
                    "articles",
                    "Articles",
                    "Manage blog articles, sections, FAQs, references, and tags",
                    "📰",
                    42
            ),
            ApiGroupSummary.of(
                    "media",
                    "Media Library",
                    "Create upload intents and manage image and document media assets",
                    "🖼️",
                    9
            ),
            ApiGroupSummary.of(
                    "bug-reports",
                    "Bug Reports",
                    "Submit public bug reports and manage report triage as a system administrator",
                    "⚠️",
                    6
            ),
            ApiGroupSummary.of(
                    "seo",
                    "SEO & Sitemaps",
                    "Public sitemaps and robots.txt for search engine discovery",
                    "🔎",
                    3
            ),
            ApiGroupSummary.of(
                    "ai",
                    "AI Features",
                    "AI-powered quiz generation, document analysis, and recommendation endpoints",
                    "🤖",
                    4
            ),
            ApiGroupSummary.of(
                    "admin",
                    "Administration",
                    "Administrative operations for managing organizations, roles, and system health",
                    "⚙️",
                    49
            )
    );

    private final List<ApiGroupSummary> visibleGroups;

    public ApiDocumentationService() { this(false, "false", "false", "false", false, false, false, false, false, "false", "false"); }

    @org.springframework.beans.factory.annotation.Autowired
    public ApiDocumentationService(
            @org.springframework.beans.factory.annotation.Value("${quizmaker.learning.sessions-enabled:false}") boolean learningEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + AssignmentDraftController.ENABLED_PROPERTY + ":false}") String assignmentDraftsEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + AssignmentPublishController.ENABLED_PROPERTY + ":false}") String assignmentPublicationEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + AssignmentAccommodationController.ENABLED_PROPERTY + ":false}") String accommodationGrantsEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + OfflineDraftReplayProperties.ENABLED + ":false}") boolean offlineDraftReplayEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + OfflineFinalReplayProperties.ENABLED + ":false}") boolean offlineFinalReplayEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + LiveJoinProperties.ENABLED + ":false}") boolean liveJoinEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + LiveMembershipService.HTTP_ENABLED + ":false}") boolean liveMembershipEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + LiveResponseService.HTTP_ENABLED + ":false}") boolean liveResponseEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + RecordingStatusService.ENABLED + ":false}") String recordingStatusEnabled,
            @org.springframework.beans.factory.annotation.Value("${"
                    + RecordingUploadController.ENABLED + ":false}") String recordingUploadEnabled
    ) {
        var groups = new java.util.ArrayList<>(GROUPS);
        if ("true".equalsIgnoreCase(recordingStatusEnabled)) {
            groups.replaceAll(group -> "media".equals(group.group())
                    ? ApiGroupSummary.of(group.group(), group.displayName(),
                            group.description() + " and read private recording status", group.icon(), group.estimatedSizeKB())
                    : group);
        }
        if ("true".equalsIgnoreCase(recordingUploadEnabled)) {
            groups.replaceAll(group -> "media".equals(group.group())
                    ? ApiGroupSummary.of(group.group(), group.displayName(),
                            group.description() + " and upload private recordings", group.icon(), group.estimatedSizeKB())
                    : group);
        }
        if (learningEnabled) {
            groups.add(ApiGroupSummary.of("learning", "Learning", "Enroll and resume fixed personal study sessions", "📚", 3));
        }
        if (offlineDraftReplayEnabled || offlineFinalReplayEnabled) {
            var description = offlineDraftReplayEnabled ? "Replay private offline draft commands" : "Replay offline answers and final submit";
            if (offlineDraftReplayEnabled && offlineFinalReplayEnabled) description = "Replay offline drafts, answers and final submit";
            groups.add(ApiGroupSummary.of("offline", "Offline Practice", description, "📥",
                    offlineDraftReplayEnabled && offlineFinalReplayEnabled ? 2 : 1));
        }
        if (liveJoinEnabled) {
            String description = liveMembershipEnabled ? "Join and manage individual Live membership" : "Join an individual Live lobby";
            if (liveResponseEnabled) description += " and submit round responses";
            groups.add(ApiGroupSummary.of("live", "Live Quiz", description, "👥",
                    (liveMembershipEnabled ? 4 : 1) + (liveResponseEnabled ? 1 : 0)));
        }
        if ("true".equalsIgnoreCase(assignmentDraftsEnabled)) {
            var description = "Create, replace and read private assignment drafts";
            boolean publicationEnabled = "true".equalsIgnoreCase(assignmentPublicationEnabled);
            groups.add(ApiGroupSummary.of("assignments", "Assignments",
                    publicationEnabled ? description + ", and publish immutable assignment versions" : description,
                    "📝", 3));
            if ("true".equalsIgnoreCase(accommodationGrantsEnabled)) {
                groups.add(ApiGroupSummary.of("accommodations", "Exam Accommodations",
                        "List, inspect, grant, supersede, and revoke scoped exam accommodations", "⏱️", 5));
            }
        }
        visibleGroups = List.copyOf(groups);
    }

    public ApiSummary buildSummary() {
        return ApiSummary.builder()
                .version(API_VERSION)
                .baseUrl(BASE_URL)
                .groups(visibleGroups)
                .fullSpecUrl(FULL_SPEC_URL)
                .fullDocsUrl(FULL_DOCS_URL)
                .build();
    }

    public List<ApiGroupSummary> listGroups() {
        return visibleGroups;
    }
}

package uk.gegc.quizmaker.features.user.domain.model;

public enum PermissionName {
    // Quiz Permissions
    QUIZ_READ("quiz", "read", "View quizzes"),
    QUIZ_CREATE("quiz", "create", "Create quizzes"),
    QUIZ_UPDATE("quiz", "update", "Update own quizzes"),
    QUIZ_DELETE("quiz", "delete", "Delete own quizzes"),
    QUIZ_PUBLISH("quiz", "publish", "Publish quizzes"),
    QUIZ_MODERATE("quiz", "moderate", "Moderate any quiz"),
    QUIZ_ADMIN("quiz", "admin", "Full quiz administration"),

    // Assignment administration always additionally requires exact ownership/scope.
    ASSIGNMENT_CREATE("assignment", "create", "Create and edit owned assignment drafts"),
    ASSIGNMENT_PUBLISH("assignment", "publish", "Publish owned assignment versions"),
    ASSIGNMENT_DELEGATE("assignment", "delegate", "Delegate eligible assignment management rights"),
    ASSIGNMENT_TRANSFER("assignment", "transfer", "Transfer assignment management"),
    ASSIGNMENT_REVOKE("assignment", "revoke", "Stop new starts for an assignment"),
    ASSIGNMENT_EXTEND_DEADLINE("assignment", "extend_deadline", "Extend the closing time of a formal exam"),
    ATTEMPT_EXTEND_TIME("attempt", "extend_time", "Extend the personal time of a formal exam attempt"),

    ASSIGNMENT_MANAGE_ATTEMPTS("assignment", "manage_attempts", "Restore or grant attempts for a formal exam"),
    ASSIGNMENT_MANAGE_ACCOMMODATIONS("assignment", "manage_accommodations", "Manage scoped examination accommodations"),
    ATTEMPT_RESTORE_PLATFORM_FAULT("attempt", "restore_platform_fault", "Restore a formal exam attempt lost to a verified platform fault"),

    // Question Permissions
    QUESTION_READ("question", "read", "View questions"),
    QUESTION_CREATE("question", "create", "Create questions"),
    QUESTION_UPDATE("question", "update", "Update own questions"),
    QUESTION_DELETE("question", "delete", "Delete own questions"),
    QUESTION_MODERATE("question", "moderate", "Moderate any question"),
    QUESTION_ADMIN("question", "admin", "Full question administration"),

    // Category Permissions
    CATEGORY_READ("category", "read", "View categories"),
    CATEGORY_CREATE("category", "create", "Create categories"),
    CATEGORY_UPDATE("category", "update", "Update categories"),
    CATEGORY_DELETE("category", "delete", "Delete categories"),
    CATEGORY_ADMIN("category", "admin", "Full category administration"),

    // Tag Permissions
    TAG_READ("tag", "read", "View tags"),
    TAG_CREATE("tag", "create", "Create tags"),
    TAG_UPDATE("tag", "update", "Update tags"),
    TAG_DELETE("tag", "delete", "Delete tags"),
    TAG_ADMIN("tag", "admin", "Full tag administration"),

    // Quiz Group Permissions
    QUIZ_GROUP_READ("quiz_group", "read", "View quiz groups"),
    QUIZ_GROUP_CREATE("quiz_group", "create", "Create quiz groups"),
    QUIZ_GROUP_UPDATE("quiz_group", "update", "Update quiz groups"),
    QUIZ_GROUP_DELETE("quiz_group", "delete", "Delete quiz groups"),
    QUIZ_GROUP_ADMIN("quiz_group", "admin", "Full quiz group administration"),

    // User Permissions
    USER_READ("user", "read", "View user profiles"),
    USER_UPDATE("user", "update", "Update own profile"),
    USER_DELETE("user", "delete", "Delete own account"),
    USER_MANAGE("user", "manage", "Manage other users"),
    USER_ADMIN("user", "admin", "Full user administration"),

    // Comment Permissions
    COMMENT_READ("comment", "read", "View comments"),
    COMMENT_CREATE("comment", "create", "Create comments"),
    COMMENT_UPDATE("comment", "update", "Update own comments"),
    COMMENT_DELETE("comment", "delete", "Delete own comments"),
    COMMENT_MODERATE("comment", "moderate", "Moderate any comment"),

    // Attempt Permissions
    ATTEMPT_CREATE("attempt", "create", "Take quizzes"),
    ATTEMPT_READ("attempt", "read", "View own attempts"),
    ATTEMPT_READ_ALL("attempt", "read_all", "View all attempts"),
    ATTEMPT_DELETE("attempt", "delete", "Delete attempts"),
    ATTEMPT_EMERGENCY_CANCEL("attempt", "emergency_cancel", "Emergency-cancel assignment attempts"),

    // Social Permissions
    BOOKMARK_CREATE("bookmark", "create", "Create bookmarks"),
    BOOKMARK_READ("bookmark", "read", "View bookmarks"),
    BOOKMARK_DELETE("bookmark", "delete", "Delete bookmarks"),
    FOLLOW_CREATE("follow", "create", "Follow users"),
    FOLLOW_DELETE("follow", "delete", "Unfollow users"),

    // Admin Permissions
    ROLE_READ("role", "read", "View roles"),
    ROLE_CREATE("role", "create", "Create roles"),
    ROLE_UPDATE("role", "update", "Update roles"),
    ROLE_DELETE("role", "delete", "Delete roles"),
    ROLE_ASSIGN("role", "assign", "Assign roles to users"),

    PERMISSION_READ("permission", "read", "View permissions"),
    PERMISSION_CREATE("permission", "create", "Create permissions"),
    PERMISSION_UPDATE("permission", "update", "Update permissions"),
    PERMISSION_DELETE("permission", "delete", "Delete permissions"),

    // Billing Permissions
    BILLING_READ("billing", "read", "View billing information and balance"),
    BILLING_WRITE("billing", "write", "Manage billing operations and purchases"),

    TRANSCRIPTION_CREATE("transcription", "create", "Request transcription of own recordings"),

    // System Permissions
    AUDIT_READ("audit", "read", "View audit logs"),
    LIVE_EVENT_HOLD_MANAGE("live-event", "hold-manage", "Manage holds on raw Live events"),
    RESULT_NOTICE_MAIL_RETRY("result-notice", "mail-retry", "Retry exhausted result notice mail within a quiz grant"),
    SYSTEM_ADMIN("system", "admin", "Full system administration"),
    NOTIFICATION_READ("notification", "read", "View notifications"),
    NOTIFICATION_CREATE("notification", "create", "Create notifications"),
    NOTIFICATION_ADMIN("notification", "admin", "Manage all notifications"),

    // Article Permissions
    ARTICLE_READ("article", "read", "View articles"),
    ARTICLE_CREATE("article", "create", "Create articles"),
    ARTICLE_UPDATE("article", "update", "Update articles"),
    ARTICLE_DELETE("article", "delete", "Delete articles"),
    ARTICLE_ADMIN("article", "admin", "Full article administration"),

    // Media Permissions
    MEDIA_READ("media", "read", "View media assets"),
    MEDIA_CREATE("media", "create", "Create media upload intents"),
    MEDIA_DELETE("media", "delete", "Delete media assets"),
    MEDIA_ADMIN("media", "admin", "Full media administration");

    private final String resource;
    private final String action;
    private final String description;

    PermissionName(String resource, String action, String description) {
        this.resource = resource;
        this.action = action;
        this.description = description;
    }

    public String getResource() {
        return resource;
    }

    public String getAction() {
        return action;
    }

    public String getDescription() {
        return description;
    }

    public String getPermissionName() {
        return this.name();
    }

    /** Seeded on upgrade and role creation. Absence on an existing role is authoritative. */
    public static boolean isInitialGrantOnly(String name) {
        return TRANSCRIPTION_CREATE.name().equals(name);
    }
} 

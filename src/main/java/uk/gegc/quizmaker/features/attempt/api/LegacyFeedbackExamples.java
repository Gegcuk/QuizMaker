package uk.gegc.quizmaker.features.attempt.api;

/** Equivalent v1 practice submissions for signed-in participants and shared attempts. */
public final class LegacyFeedbackExamples {
    private LegacyFeedbackExamples() { }

    public static final String SINGLE = """
            Once the server accepts and locks this answer, the receipt includes its score and any next question.
            The three deprecated v1 preferences still select optional feedback for this item only. Omitted or null
            preferences default to false. Missing isCorrect does not mean incorrect. An explanation may be absent.
            Review and final results are separate. A duplicate returns 422, even with different preferences.
            After an interrupted submission, reconnect to the original attempt. No idempotency key.
            """;
    public static final String BATCH = """
            ALL_AT_ONCE only. Submit distinct questions together. A duplicate or unsupported mode returns 422. Each answer independently selects its optional
            feedback using the same v1 preferences as single submission. Results follow input order.
            A rejected batch returns one problem without accepting any items or returning partial feedback.
            """;

    public static final String COMPACT_REQUEST = """
            {"questionId":"10000000-0000-4000-8000-000000000001","response":{"answer":true}}
            """;
    public static final String CORRECTNESS_REQUEST = """
            {"questionId":"10000000-0000-4000-8000-000000000001","response":{"answer":true},"includeCorrectness":true}
            """;
    public static final String FULL_REQUEST = """
            {"questionId":"10000000-0000-4000-8000-000000000001","response":{"answer":true},
             "includeCorrectness":true,"includeCorrectAnswer":true,"includeExplanation":true}
            """;
    private static final String RECEIPT = """
            {"answerId":"20000000-0000-4000-8000-000000000001","questionId":"10000000-0000-4000-8000-000000000001",
             "contractVersion":1,"answeredAt":"2026-11-06T12:01:00Z","score":1.0,
            """;
    public static final String COMPACT = RECEIPT + """
             "correctAnswerAvailability":"NOT_INCLUDED"}
            """;
    public static final String CORRECTNESS = RECEIPT + """
             "isCorrect":true,"correctAnswerAvailability":"NOT_INCLUDED"}
            """;
    private static final String SOLUTION = """
             "correctAnswerAvailability":"AVAILABLE","correctAnswer":{"answer":true},"explanation":"Paris is the capital of France."}
            """;
    public static final String FULL = RECEIPT + "\"isCorrect\":true," + SOLUTION;

    public static final String MIXED_REQUEST = "{\"answers\":[" + COMPACT_REQUEST + """
            ,{"questionId":"10000000-0000-4000-8000-000000000002","response":{"answer":false},
              "includeCorrectness":true,"includeCorrectAnswer":true,"includeExplanation":true}]}
            """;
    public static final String MIXED = "[" + COMPACT + """
            ,{"answerId":"20000000-0000-4000-8000-000000000002","questionId":"10000000-0000-4000-8000-000000000002",
              "contractVersion":1,"answeredAt":"2026-11-06T12:01:01Z","score":0.0,"isCorrect":false,
              "correctAnswerAvailability":"AVAILABLE","correctAnswer":{"answer":true},"explanation":"Berlin is the capital of Germany."}]
            """;

    private static final String REVIEW_HEADER = """
            {"attemptId":"30000000-0000-4000-8000-000000000001","quizId":"40000000-0000-4000-8000-000000000001",
             "userId":"50000000-0000-4000-8000-000000000001","startedAt":"2026-11-06T12:00:00Z",
             "completedAt":"2026-11-06T12:10:00Z","totalScore":1.0,"correctCount":1,"totalQuestions":1,
             "answers":[{"questionId":"10000000-0000-4000-8000-000000000001","type":"TRUE_FALSE","contractVersion":1,
             "questionText":"Paris is the capital of France.","questionSafeContent":{},"contentAvailability":"AVAILABLE",
             "answeredAt":"2026-11-06T12:01:00Z","score":1.0,"isCorrect":true,
            """;
    public static final String REVIEW = REVIEW_HEADER + """
             "responseAvailability":"AVAILABLE","userResponse":{"answer":true},
            """ + SOLUTION + "]}";
    public static final String KEY = REVIEW_HEADER + """
             "responseAvailability":"NOT_INCLUDED",
            """ + SOLUTION + "]}";
}

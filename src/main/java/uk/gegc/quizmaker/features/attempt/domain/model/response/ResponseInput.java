package uk.gegc.quizmaker.features.attempt.domain.model.response;

import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

/** Stable instruction and field codes for the public v2 answer controls. */
public enum ResponseInput {
    SELECT_ONE_OPTION(Field.SELECTED_OPTION_ID),
    SELECT_MULTIPLE_OPTIONS(Field.SELECTED_OPTION_IDS),
    SELECT_TRUE_OR_FALSE(Field.ANSWER),
    FILL_GAPS(Field.ANSWERS),
    ORDER_ITEMS(Field.ORDERED_ITEM_IDS),
    ENTER_TEXT(Field.ANSWER),
    MATCH_PAIRS(Field.MATCHES),
    SELECT_STATEMENTS(Field.SELECTED_STATEMENT_IDS);

    public enum Field {
        SELECTED_OPTION_ID, SELECTED_OPTION_IDS, ANSWER, ANSWERS, ORDERED_ITEM_IDS, MATCHES, SELECTED_STATEMENT_IDS
    }

    private final Field field;

    ResponseInput(Field field) {
        this.field = field;
    }

    public Field field() {
        return field;
    }

    public static ResponseInput forType(QuestionType type) {
        return switch (type) {
            case MCQ_SINGLE -> SELECT_ONE_OPTION;
            case MCQ_MULTI -> SELECT_MULTIPLE_OPTIONS;
            case TRUE_FALSE -> SELECT_TRUE_OR_FALSE;
            case FILL_GAP -> FILL_GAPS;
            case ORDERING -> ORDER_ITEMS;
            case OPEN -> ENTER_TEXT;
            case MATCHING -> MATCH_PAIRS;
            case COMPLIANCE -> SELECT_STATEMENTS;
            case HOTSPOT -> null; // This family has a separate public media-delivery gate.
        };
    }
}

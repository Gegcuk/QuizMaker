package uk.gegc.quizmaker.features.billing.application;

import uk.gegc.quizmaker.features.billing.api.dto.EstimationDto;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromDocumentRequest;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Estimates generation and transcription separately. An estimate never authorizes paid work.
 */
public interface EstimationService {

    enum TextSource { TEXT, LINK }

    /** Advisory price only. The generation command still requires its own exact quote. */
    record TextEstimate(TextSource source, String tariffVersion, long billingTokens) {
        @Override public String toString() { return "TextEstimate[redacted]"; }
    }

    /**
     * Price the authorized, selected text before document persistence. The server measures
     * the extracted text in String.length() units, as for document chunks. Never use URL
     * length, raw HTML, file size or client-supplied measurements.
     */
    TextEstimate estimateTextGeneration(TextSource source, long selectedCharacters, Set<QuestionType> questionTypes);

    /**
     * Both AUDIO and VIDEO use the selected audio from the recording authority. The stage
     * owner serializes this read and stores a new offer before display. A subsequent read
     * must supply that stored offer through the authority. Propagates TranscriptionQuoteService.Rejected.
     */
    TranscriptionQuote estimateTranscription(UUID recordingId);

    /**
     * Estimate tokens required to generate a quiz from a document based on the request scope and parameters.
     *
     * @param documentId Document to base the estimation on.
     * @param request    Quiz generation request (scope, questions per type, etc.).
     * @return Estimation DTO with LLM and billing tokens and currency; flagged as an estimate.
     */
    EstimationDto estimateQuizGeneration(UUID documentId, GenerateQuizFromDocumentRequest request);

    /**
     * Convert LLM tokens to billing tokens per configured ratio with ceil rounding.
     */
    long llmTokensToBillingTokens(long llmTokens);

    /**
     * Compute actual billing tokens from generated questions for commit.
     * Uses the same EOT table and tokenizer input as estimation.
     *
     * @param questions Generated questions to compute tokens for
     * @param difficulty Difficulty level used for generation
     * @param inputPromptTokens Input prompt tokens used (from estimation)
     * @return Actual billing tokens to commit
     */
    long computeActualBillingTokens(List<Question> questions, Difficulty difficulty, long inputPromptTokens);
}


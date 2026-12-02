package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.FormOptionOrder;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.application.contract.ResolvedQuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException.require;

/** Pure projection; never serializes QuestionRevision or copies arbitrary JSON into participant data. */
public final class ParticipantFormProjector {
    private ParticipantFormProjector() { }

    public static ParticipantForm project(FixedForm form, QuizRevision revision, FormOptionOrder order,
                                         Map<UUID, ResolvedQuestionContracts> contracts) {
        return project(form, revision, order, contracts, java.util.Set.of(), Projection.FLAT);
    }

    /**
     * View-only text projection. Media-bearing items must be identified from the saved revision;
     * the caller separately applies current disclosure and the exact-binding media reader. This
     * does not enable media materialization/start or serialize attachment URLs from author content.
     */
    public static ParticipantForm projectForView(FixedForm form, QuizRevision revision, FormOptionOrder order,
                                                Map<UUID, ResolvedQuestionContracts> contracts,
                                                java.util.Set<UUID> mediaItems) {
        require(mediaItems != null, INVALID_INPUT);
        return project(form, revision, order, contracts, mediaItems, Projection.FLAT);
    }

    /** Shared projection and validation of the committed scenario prefix. */
    public static ParticipantForm projectBranch(FixedForm form, QuizRevision revision, FormOptionOrder order,
                                                Map<UUID, ResolvedQuestionContracts> contracts) {
        return project(form, revision, order, contracts, java.util.Set.of(), Projection.BRANCH);
    }

    /** Internal materialization of selected items. Section delivery still requires its own visibility checks. */
    public static ParticipantForm projectStructured(FixedForm form, QuizRevision revision, FormOptionOrder order,
                                                   Map<UUID, ResolvedQuestionContracts> contracts) {
        return project(form, revision, order, contracts, java.util.Set.of(), Projection.STRUCTURED);
    }

    private static ParticipantForm project(FixedForm form, QuizRevision revision, FormOptionOrder order,
                                          Map<UUID, ResolvedQuestionContracts> contracts, java.util.Set<UUID> mediaItems,
                                          Projection projection) {
        require(form != null && revision != null && order != null && contracts != null, INVALID_INPUT);
        require(switch (projection) {
            case FLAT -> revision.flat();
            case BRANCH -> revision.scenarioGraph() != null;
            case STRUCTURED -> revision.structured();
        }, INPUT_MISMATCH);
        require(form.quizRevisionId().equals(revision.id()) && form.id().equals(order.formId()), INPUT_MISMATCH);
        require(form.items().size() == order.items().size(), INPUT_MISMATCH);
        var sources = new HashMap<UUID, QuizRevision.Item>();
        revision.items().forEach(item -> sources.put(item.id(), item));
        var orders = new HashMap<UUID, FormOptionOrder.Item>();
        order.items().forEach(item -> orders.put(item.formItemId(), item));
        var result = new ArrayList<ParticipantForm.Item>();
        for (var item : form.items()) {
            var source = sources.get(item.sourceItemId());
            var options = orders.get(item.id());
            require(source != null && options != null && item.sourceItemId().equals(options.sourceItemId()), INPUT_MISMATCH);
            var question = source.question();
            var pair = contracts.get(question.id());
            require(pair != null && pair.binding().equals(options.binding()), INPUT_MISMATCH);
            var content = projectContent(question, pair, options.optionIds(), mediaItems.contains(item.id()));
            result.add(new ParticipantForm.Item(item.id(), item.position(), question.type(), question.questionText(), content));
        }
        require(form.items().stream().map(FixedForm.Item::id).collect(java.util.stream.Collectors.toSet()).containsAll(mediaItems), INPUT_MISMATCH);
        return new ParticipantForm(form.id(), form.schemaVersion(), result);
    }

    private enum Projection { FLAT, BRANCH, STRUCTURED }

    /** A new scenario item must be renderable by the text-only participant delivery boundary. */
    public static void requireBranchDelivery(QuestionRevision question, ResolvedQuestionContracts contracts,
                                             List<UUID> optionIds) {
        requireTextOnly(projectContent(question, contracts, optionIds, false));
    }

    /** Section delivery checks media requirements before committing a position or delivery marker. */
    public static void requireSectionDelivery(QuestionRevision question, ResolvedQuestionContracts contracts) {
        requireTextOnly(participantContent(question, contracts, false));
    }

    private static void requireTextOnly(ParticipantContent content) {
        boolean requiresMedia = content instanceof ParticipantContent.Hotspot
                || (content instanceof ParticipantContent.Matching matching
                    && Stream.concat(matching.left().stream(), matching.right().stream()).anyMatch(option -> option.image() != null))
                || (content instanceof ParticipantContent.Compliance compliance
                    && compliance.statements().stream().anyMatch(statement -> statement.image() != null));
        require(!requiresMedia, UNSUPPORTED_MEDIA);
    }

    private static ParticipantContent projectContent(QuestionRevision question, ResolvedQuestionContracts pair,
                                                     List<UUID> optionIds, boolean separateAttachment) {
        var content = participantContent(question, pair, separateAttachment);
        try {
            return orderedContent(question.type(), content, optionIds);
        } catch (FormMaterializationException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new FormMaterializationException(INVALID_MATERIAL);
        }
    }

    private static ParticipantContent participantContent(QuestionRevision question, ResolvedQuestionContracts pair,
                                                         boolean separateAttachment) {
        // Media retention/generation authority belongs to the real publication/media integrations.
        boolean media = question.attachmentAssetId() != null || question.attachmentUrl() != null;
        // HOTSPOT has an explicit internal retained-image projection. Public rendering is still
        // unsupported; this opt-in permits real start/answer/grading integration without a URL fallback.
        require(!media || separateAttachment || question.type() == QuestionType.HOTSPOT, UNSUPPORTED_MEDIA);
        require(!separateAttachment || question.attachmentAssetId() != null, INPUT_MISMATCH);
        ParticipantContent content;
        try {
            content = separateAttachment ? pair.response().participantContentWithSeparateAttachment(question)
                    : pair.response().participantContent(question);
            require(content != null, INVALID_MATERIAL);
            if (media && !separateAttachment)
                require(content instanceof ParticipantContent.Hotspot hotspot
                        && hotspot.imageAssetId().equals(question.attachmentAssetId()), UNSUPPORTED_MEDIA);
            return content;
        } catch (ContractResolutionException failure) {
            // A bounded message does not make adapter-supplied causes/suppressed data safe.
            throw new ContractResolutionException(failure.reason());
        } catch (FormMaterializationException failure) {
            throw new FormMaterializationException(failure.reason());
        } catch (RuntimeException failure) {
            // Adapter diagnostics can contain raw source/answers. Do not preserve them as causes.
            throw new FormMaterializationException(INVALID_MATERIAL);
        }
    }

    public static ParticipantContent orderedContent(QuestionType type, ParticipantContent content, List<UUID> order) {
        return switch (type) {
            case MCQ_SINGLE, MCQ_MULTI -> {
                require(content instanceof ParticipantContent.Choices, INVALID_MATERIAL);
                yield new ParticipantContent.Choices(reorder(((ParticipantContent.Choices) content).options(), order));
            }
            case TRUE_FALSE -> {
                require(content instanceof ParticipantContent.TrueFalse && order.isEmpty(), INVALID_MATERIAL);
                yield content;
            }
            case OPEN -> {
                require(content instanceof ParticipantContent.Open && order.isEmpty(), INVALID_MATERIAL);
                yield content;
            }
            case MATCHING -> {
                require(content instanceof ParticipantContent.Matching, INVALID_MATERIAL);
                var matching = (ParticipantContent.Matching) content;
                var all = new HashMap<UUID, ParticipantContent.MatchingOption>();
                matching.left().forEach(option -> all.put(option.id(), option));
                matching.right().forEach(option -> all.put(option.id(), option));
                require(all.size() == order.size() && all.keySet().containsAll(order), INVALID_MATERIAL);
                require(order.subList(0, matching.left().size()).equals(matching.left().stream()
                        .map(ParticipantContent.MatchingOption::id).toList()), INVALID_MATERIAL);
                yield new ParticipantContent.Matching(matching.left(), order.subList(matching.left().size(), order.size())
                        .stream().map(all::get).toList());
            }
            case COMPLIANCE -> {
                require(content instanceof ParticipantContent.Compliance, INVALID_MATERIAL);
                var statements = ((ParticipantContent.Compliance) content).statements();
                var byId = new HashMap<UUID, ParticipantContent.ComplianceStatement>();
                statements.forEach(statement -> byId.put(statement.id(), statement));
                require(byId.size() == order.size() && new java.util.HashSet<>(order).equals(byId.keySet()), INVALID_MATERIAL);
                yield new ParticipantContent.Compliance(order.stream().map(byId::get).toList());
            }
            case HOTSPOT -> {
                require(content instanceof ParticipantContent.Hotspot, INVALID_MATERIAL);
                var hotspot = (ParticipantContent.Hotspot) content;
                var byId = new HashMap<UUID, ParticipantContent.HotspotRegion>();
                hotspot.regions().forEach(region -> byId.put(region.id(), region));
                require(byId.size() == order.size() && new java.util.HashSet<>(order).equals(byId.keySet()), INVALID_MATERIAL);
                yield new ParticipantContent.Hotspot(hotspot.imageAssetId(), hotspot.imageDescription(),
                        order.stream().map(byId::get).toList());
            }
            case FILL_GAP -> {
                require(content instanceof ParticipantContent.FillGap, INVALID_MATERIAL);
                var gap = (ParticipantContent.FillGap) content;
                yield new ParticipantContent.FillGap(gap.text(), gap.gaps(), reorder(gap.options(), order));
            }
            case ORDERING -> {
                require(content instanceof ParticipantContent.Ordering, INVALID_MATERIAL);
                yield new ParticipantContent.Ordering(reorder(((ParticipantContent.Ordering) content).items(), order));
            }
            default -> throw new FormMaterializationException(UNSUPPORTED_FAMILY);
        };
    }

    private static List<ParticipantContent.Option> reorder(List<ParticipantContent.Option> options, List<UUID> order) {
        var byId = new HashMap<UUID, ParticipantContent.Option>();
        options.forEach(option -> byId.put(option.id(), option));
        require(byId.size() == order.size() && byId.keySet().containsAll(order), INVALID_MATERIAL);
        return order.stream().map(byId::get).toList();
    }
}

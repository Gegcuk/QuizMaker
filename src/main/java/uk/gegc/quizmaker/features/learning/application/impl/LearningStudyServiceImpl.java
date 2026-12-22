package uk.gegc.quizmaker.features.learning.application.impl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.learning.application.*;
import uk.gegc.quizmaker.features.learning.config.LearningDueSelectionConfig;
import uk.gegc.quizmaker.features.learning.domain.model.*;
import uk.gegc.quizmaker.features.learning.domain.model.LearningReview.Mode;
import uk.gegc.quizmaker.features.learning.domain.model.LearningSession.Source;
import uk.gegc.quizmaker.features.learning.domain.repository.*;
import uk.gegc.quizmaker.features.question.application.PublishedQuestionContractService;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Supplier;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningSessionException.Reason.*;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningSessionException.require;

@Service
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
@Transactional(isolation = Isolation.READ_COMMITTED)
@ConditionalOnProperty(name = "quizmaker.learning.sessions-enabled", havingValue = "true")
public class LearningStudyServiceImpl implements LearningStudyService {
    private final AuthenticatedUserLookup users;
    private final List<LearningSessionSourceVerifier> authorities;
    private final LearningCommandBudget budget;
    private final LearningStudyRepository repository;
    private final PublishedQuestionContractService bindings;
    private final LearningScheduleService schedules;
    private final List<LearningCycleService> mixedCycles;
    private final LearningDueSelectionService selection;
    private final LearningHistorySelectionService history;
    private final LearningHistoryAccess historyAccess;
    private final LearningDueSelectionConfig limits;
    private final LearningItemMaterial material;
    private final LearningSessionService sessions;
    private final LearningFormService forms;
    private final LearningFormRepository formRepository;
    private final LearningSetService sets;
    private final Environment environment;
    private final Clock clock;
    private final MeterRegistry metrics;

    @Override public Enrollment enroll(Enroll command) {
        return execute("enroll", () -> {
            require(command != null && command.source() != null && command.commandId() != null
                    && command.questions() != null && !command.questions().isEmpty(), INVALID_INPUT);
            var source = command.source();
            UUID learner = LearningActor.lock(users);
            require(authorities.size() == 1 && authorities.get(0).allows(learner, source), SOURCE_UNAVAILABLE);
            UUID key = command.commandId();
            budget.chargeIfNew(learner, () -> repository.enrollment(learner, key).isPresent());
            var saved = repository.enrollment(learner, key);
            if (saved.isPresent()) {
                require(saved.get().revisionId().equals(source.quizRevisionId()), CONFLICT);
                var items = repository.enrolledItems(learner, key);
                require(saved.get().count() == items.size(), CORRUPT);
                require(command.questions().equals(items.stream().map(EnrolledItem::questionRevisionId).toList()), CONFLICT);
                return new Observed<>(new Enrollment(source, items), "replayed");
            }
            Integer max = limits.getMaxBatchSize();
            require(max != null && max > 0 && max < Integer.MAX_VALUE, PERSISTENCE_UNAVAILABLE);
            require(command.questions().size() <= max, INVALID_INPUT);
            var questions = new ArrayList<>(command.questions());
            require(!questions.contains(null) && new HashSet<>(questions).size() == questions.size(), INVALID_INPUT);
            prepare(source);
            material.describe(learner, source, questions);
            var enrolled = new ArrayList<EnrolledItem>(questions.size());
            for (var question : questions) {
                var current = schedules.execute(new LearningScheduleService.Enroll(1, UUID.randomUUID(),
                        source, question, FsrsManifest.approved())).snapshot().expected();
                enrolled.add(new EnrolledItem(question, current.cycleId(), current.cycleVersion()));
            }
            repository.recordEnrollment(learner, key, source.quizRevisionId(), enrolled);
            return new Observed<>(new Enrollment(source, enrolled), "enrolled");
        });
    }

    @Override public LearningFormService.View start(Start command) {
        String operation = command == null || command.historySelection() == null ? "start"
                : switch (command.historySelection()) {
                    case INCORRECT_ONLY -> "start_history_mistakes";
                    case UNSEEN_ONLY -> "start_history_unanswered";
                };
        return execute(operation, () -> {
            require(command != null && (command.source() == null) != (command.setId() == null) && command.commandId() != null
                    && command.limit() > 0 && command.mode() != null, INVALID_INPUT);
            boolean nested = command.setId() != null;
            var historyMode = command.historySelection();
            boolean explicit = historyMode == null && command.mode() != Mode.DUE;
            if (explicit) {
                require(command.limit() == 1 && command.questionRevisionId() != null
                        && nested == (command.selectedPublication() != null), INVALID_INPUT);
            } else {
                require(command.questionRevisionId() == null && command.selectedPublication() == null, INVALID_INPUT);
                require(historyMode == null || !nested && command.mode() == Mode.PRACTICE, INVALID_INPUT);
            }
            if (nested) budget.lockForMutation(LearningActor.lock(users));
            boolean newStartsAllowed = !nested || environment.getProperty("quizmaker.learning.nested-sessions-enabled", Boolean.class, false)
                    && environment.getProperty("quizmaker.learning.sets-enabled", Boolean.class, false);
            if (historyMode != null) {
                newStartsAllowed = environment.getProperty("quizmaker.learning.history-sessions-enabled", Boolean.class, false);
            }
            // Session creation already owns D33 admission. Capture and materialization belong to that same command.
            var creation = sessions.create(new LearningSessionService.Create(1, command.commandId(), command.source(),
                    FsrsManifest.approved(), command.setId(), newStartsAllowed));
            var session = creation.session();
            if (creation.replayed()) {
                var saved = repository.start(session.id()).orElseThrow(() -> new LearningSessionException(CONFLICT));
                authorizeHistory(session, saved);
                require(saved.limit() == command.limit() && saved.mode() == command.mode()
                        && Objects.equals(saved.selectedQuestion(), command.questionRevisionId())
                        && saved.historySelection() == historyMode, CONFLICT);
                var view = readForm(session.id(), saved);
                if (nested && command.mode() != Mode.DUE) {
                    require(view.form().items().size() == 1, CORRUPT);
                    require(command.selectedPublication().equals(view.form().items().get(0).publication()), CONFLICT);
                }
                return new Observed<>(withProgress(view, saved.mode(), 0, false), "replayed");
            }
            if (historyMode != null) return startFromHistory(session, command);

            List<Selected> reviewItems;
            List<LearningForm.Item> selected;
            if (nested) {
                reviewItems = selectNested(command);
                selected = material.describeNested(session.learnerId(), reviewItems.stream().map(item ->
                        new LearningPublicationItems.Reference(item.source(), item.question())).toList());
            } else {
                reviewItems = select(session.source(), command).stream().map(item ->
                        new Selected(session.source(), item.questionRevisionId(), item.expected())).toList();
                selected = material.describe(session.learnerId(), session.source(), reviewItems.stream().map(Selected::question).toList());
            }
            boolean shuffled = !nested && command.mode() == Mode.DUE && repository.shuffleQuestions(session.source().quizId());
            var items = LearningForm.presentationOrder(selected, shuffled, java.util.concurrent.ThreadLocalRandom.current());
            var view = forms.materialize(new LearningFormService.Materialize(1, session.id(), items)).view();
            // The real schedule writer revalidates the selected identity/version and requires the committed-in-scope form.
            for (var item : reviewItems) {
                if (mixedCycles.size()==1) mixedCycles.get(0).capture(item.source(),item.question(),item.expected(),session.id(),command.mode()==Mode.PRACTICE);
                else schedules.execute(new LearningScheduleService.Capture(1, UUID.randomUUID(), item.source(),
                        item.question(), item.expected(), session.id()));
            }
            repository.recordStart(session.id(), view.form().id(), command.limit(), shuffled,
                    command.mode(), command.questionRevisionId(), null, null);
            return new Observed<>(withProgress(view, command.mode(), 0, false), items.isEmpty() ? "empty" : "started");
        });
    }

    private Observed<LearningFormService.View> startFromHistory(LearningSession session, Start command) {
        var snapshot = history.selectForSession(new LearningHistorySelectionService.Select(1, session.source(),
                command.historySelection(), command.limit(), null));
        var selected = snapshot.selection();
        switch (selected.availability()) {
            case SOURCE_UNAVAILABLE -> throw new LearningSessionException(SOURCE_UNAVAILABLE);
            case LEGACY_UNKNOWN, UNSUPPORTED -> throw new LearningSessionException(UNSUPPORTED_VERSION);
            case COMPLETE -> { }
        }
        var questions = selected.items().stream().map(LearningHistorySelection.Item::questionRevisionId).toList();
        if (!questions.isEmpty()) prepare(session.source());
        var items = material.describe(session.learnerId(), session.source(), questions);
        require(items.stream().map(LearningForm.Item::sourceItemId).toList()
                .equals(selected.items().stream().map(LearningHistorySelection.Item::sourceItemId).toList()), CORRUPT);
        var view = forms.materialize(new LearningFormService.Materialize(1, session.id(), items)).view();
        Integer resultCount = selected.mode() == LearningHistorySelection.Mode.INCORRECT_ONLY ? snapshot.resultIds().size() : null;
        repository.recordStart(session.id(), view.form().id(), command.limit(), false, Mode.PRACTICE, null,
                selected.mode(), resultCount);
        repository.recordHistoryResults(view.form().id(), snapshot.resultIds());
        historyAccess.requireAccess(session, view.form().id(), selected.mode(), resultCount);
        return new Observed<>(withProgress(view, Mode.PRACTICE, 0, false), items.isEmpty() ? "empty" : "started");
    }

    private void prepare(Source source) {
        if (repository.prepared(source.quizRevisionId())) return;
        bindings.bind(source.quizId(), source.quizRevisionId());
        repository.recordPreparation(source.quizRevisionId());
    }

    private void authorizeHistory(LearningSession session, LearningStudyRepository.Start start) {
        if (start.historySelection() == null) return;
        require(session.setId() == null, CORRUPT);
        require(Integer.valueOf(1).equals(start.historySelectionVersion()), UNSUPPORTED_VERSION);
        historyAccess.requireAccess(session, start.formId(), start.historySelection(), start.historyResultCount());
    }

    private record Selected(Source source, UUID question, LearningSchedule.Expected expected) { }

    private List<Selected> selectNested(Start command) {
        if (command.mode() == Mode.DUE) {
            return sets.selectDue(command.setId(), command.limit()).stream()
                    .map(item -> new Selected(item.source(), item.questionRevisionId(), item.expected())).toList();
        }
        Source source = command.selectedPublication();
        sets.requireItem(command.setId(), source, command.questionRevisionId());
        return select(source, command).stream().map(item ->
                new Selected(source, item.questionRevisionId(), item.expected())).toList();
    }

    private List<LearningDueSelection.Item> select(LearningSession.Source source, Start command) {
        if (command.mode() == Mode.DUE) {
            if (mixedCycles.size()==1) return mixedCycles.get(0).due(source,command.limit());
            return selection.select(new LearningDueSelectionService.Select(1, source, command.limit(), null)).items();
        }
        var question = command.questionRevisionId();
        if (mixedCycles.size()==1) {
            var current=mixedCycles.get(0).readyForCapture(source,question);
            require(command.mode()!=Mode.EARLY || current.dueAt().isAfter(clock.instant().truncatedTo(ChronoUnit.MICROS)),STALE_REVIEW);
            return List.of(new LearningDueSelection.Item(question,current.expected(),current.dueAt()));
        }
        var schedule = schedules.read(source, question);
        require(command.mode() != Mode.EARLY
                || schedule.state().dueAt().isAfter(clock.instant().truncatedTo(ChronoUnit.MICROS)), STALE_REVIEW);
        return List.of(new LearningDueSelection.Item(question, schedule.expected(), schedule.state().dueAt()));
    }

    @Override public LearningFormService.View resume(UUID sessionId) {
        return execute("resume", () -> {
            var session = sessions.read(sessionId);
            // All fresh mutations take this row exclusively before progress or cycle locks.
            // Share it first so a multi-item read cannot invert completion/supersession locks.
            budget.lockForInspection(session.learnerId());
            var start = repository.start(session.id()).orElseThrow(() -> new LearningSessionException(UNAVAILABLE));
            authorizeHistory(session, start);
            var saved = readForm(session.id(), start);
            var view = withProgress(saved, start.mode(), start.reviewedItems(), start.superseded());
            if (start.historySelection() == null && view.progress().status() == LearningReview.Status.ACTIVE
                    && !reviewable(session, view.form(), start.reviewedItems())) {
                // The response that completed or superseded this session committed after the progress read above.
                var current = repository.start(session.id()).orElseThrow(() -> new LearningSessionException(UNAVAILABLE));
                require(current.formId().equals(saved.form().id()), CORRUPT);
                view = withProgress(saved, current.mode(), current.reviewedItems(), current.superseded());
                require(view.progress().status() != LearningReview.Status.ACTIVE, CORRUPT);
            }
            return new Observed<>(view, "resumed");
        });
    }

    /**
     * An active view offers RESPOND only while the next response can pass the same schedule checks: a middle
     * answer reads its own item, and the final answer releases every capture of the form. Each checked item must
     * be readable under the supported strategy and approved manifest; damaged evidence fails. The final read
     * visits each capture once, as the release does. False means the captures were already released, which only
     * completion or supersession does.
     */
    private boolean reviewable(LearningSession session, LearningForm form, int position) {
        boolean last = position == form.items().size() - 1;
        List<LearningStudyRepository.Capture> captures = last ? repository.captures(session.id(), form.id())
                : repository.capture(session.id(), form.id(), position).map(List::of).orElse(List.of());
        if (captures.isEmpty()) return false;
        require(captures.size() == (last ? form.items().size() : 1), CORRUPT);
        for (var capture : captures) {
            require(capture.position() >= 0 && capture.position() < form.items().size()
                    && capture.questionRevisionId().equals(form.items().get(capture.position()).questionRevisionId()), CORRUPT);
            verifyActive(capture);
            var source = form.items().get(capture.position()).publicationOr(session.source());
            if (mixedCycles.size()==1) mixedCycles.get(0).read(source,capture.questionRevisionId());
            else schedules.read(source, capture.questionRevisionId());
        }
        return true;
    }

    @Override public LearningReview.Acknowledgement respond(LearningReview.Command command) {
        return execute("respond", () -> {
            require(command != null && command.sessionId() != null && command.commandId() != null
                    && command.expectedVersion() > 0 && command.sourceItemId() != null && command.rating() != null
                    && command.response() != null && command.response().isObject(), INVALID_INPUT);
            var session = sessions.read(command.sessionId());
            UUID learner = session.learnerId();
            LearningForm nestedForm = null;
            if (session.setId() != null) {
                budget.lockForMutation(learner);
                nestedForm = formRepository.find(session).orElseThrow(() -> new LearningSessionException(UNAVAILABLE));
                material.authorizeNested(session, nestedForm.items());
            } else {
                // Recheck the saved history before budget admission or returning an old acknowledgement.
                authorizeHistory(session, repository.start(session.id())
                        .orElseThrow(() -> new LearningSessionException(UNAVAILABLE)));
            }
            String fingerprint = fingerprint(command);
            budget.chargeIfNew(learner, () -> {
                if (repository.response(learner, command.commandId()).isPresent()) return true;
                // Admission invokes this before and after taking the learner lock, before any
                // rate-limit refusal. Preserve the existing FSRS/practice namespaces.
                if (mixedCycles.size()==1) require(!repository.responseCommandConflicts(learner,session.id(),
                        command.sourceItemId(),command.commandId()),CONFLICT);
                return false;
            });
            var receipt = repository.response(learner, command.commandId());
            if (receipt.isPresent()) {
                require(receipt.get().fingerprint().equals(fingerprint), CONFLICT);
                return new Observed<>(receipt.get().acknowledgement(), "replayed");
            }

            var start = repository.lockStart(session.id()).orElseThrow(() -> new LearningSessionException(UNAVAILABLE));
            require(!start.superseded(), REVIEW_SUPERSEDED);
            var form = nestedForm == null
                    ? formRepository.find(session).orElseThrow(() -> new LearningSessionException(CORRUPT)) : nestedForm;
            require(start.formId().equals(form.id()), CORRUPT);
            int position = start.reviewedItems();
            var current = progress(form, position, false);
            require(!current.completed(), REVIEW_COMPLETE);
            require(command.expectedVersion() == current.version() && command.sourceItemId().equals(current.nextItemId()),
                    STALE_REVIEW);
            var item = form.items().get(position);
            String response = material.validateResponse(session, item, command.response());
            Instant nextDue = null;
            if (start.historySelection() == null) {
                var capture = repository.capture(session.id(), form.id(), position)
                        .orElseThrow(() -> new LearningSessionException(STALE_REVIEW));
                require(capture.questionRevisionId().equals(item.questionRevisionId()), CORRUPT);
                verifyActive(capture);
                if (start.mode() != Mode.PRACTICE) {
                    nextDue = rate(item.publicationOr(session.source()), capture, command, start.mode());
                    repository.supersedeOverlaps(session.id(), capture.captured());
                }
            }
            var next = progress(form, position + 1, false);
            var result = new LearningReview.Acknowledgement(session.id(), command.commandId(), item.reference(), next, nextDue);
            repository.recordResponse(learner, form.id(), command.rating(), fingerprint, response, result);
            if (next.completed() && start.historySelection() == null) release(session, form);
            return new Observed<>(result, next.completed() ? "completed" : "accepted");
        });
    }

    private Instant rate(Source source, LearningStudyRepository.Capture capture,
                         LearningReview.Command command, Mode mode) {
        require(capture.activeSequence() == capture.captured().sequence(), STALE_REVIEW);
        try {
            if (mixedCycles.size()==1) return mixedCycles.get(0).rate(source,capture.questionRevisionId(),
                    capture.captured(),command.rating(),command.commandId(),mode==Mode.DUE);
            if (mode == Mode.DUE) {
                var snapshot = schedules.read(source, capture.questionRevisionId());
                require(capture.captured().equals(snapshot.expected())
                        && !snapshot.state().dueAt().isAfter(clock.instant().truncatedTo(ChronoUnit.MICROS)), STALE_REVIEW);
            }
            return schedules.execute(new LearningScheduleService.Rate(1, command.commandId(), source,
                    capture.questionRevisionId(), capture.captured(), command.rating())).snapshot().state().dueAt();
        } catch (LearningScheduleException failure) {
            if (failure.reason() == LearningScheduleException.Reason.STALE_STATE) throw new LearningSessionException(STALE_REVIEW);
            throw failure;
        }
    }

    private void release(LearningSession session, LearningForm form) {
        var captures = repository.captures(session.id(), form.id());
        require(captures.size() == form.items().size(), CORRUPT);
        for (int position = 0; position < captures.size(); position++) {
            var capture = captures.get(position);
            require(capture.position() == position
                    && capture.questionRevisionId().equals(form.items().get(position).questionRevisionId()), CORRUPT);
            verifyActive(capture);
            var expected = new LearningSchedule.Expected(capture.captured().cycleId(), capture.captured().cycleVersion(),
                    capture.activeSequence());
            var source = form.items().get(position).publicationOr(session.source());
            if (mixedCycles.size()==1) mixedCycles.get(0).release(source,capture.questionRevisionId(),expected,session.id());
            else schedules.execute(new LearningScheduleService.Release(1, UUID.randomUUID(), source,
                    capture.questionRevisionId(), expected, session.id()));
        }
    }

    private void verifyActive(LearningStudyRepository.Capture capture) {
        require("fsrs/v1".equals(capture.strategy()) || mixedCycles.size()==1 && "custom/v1".equals(capture.strategy()), UNSUPPORTED_VERSION);
        require(capture.activeSequence() != null, STALE_REVIEW);
    }

    private static String fingerprint(LearningReview.Command command) {
        var input = JsonNodeFactory.instance.objectNode().put("sessionId", command.sessionId().toString())
                .put("expectedVersion", command.expectedVersion()).put("sourceItemId", command.sourceItemId().toString())
                .put("rating", command.rating().name()).set("response", command.response());
        try { return CanonicalCommandInput.fingerprint(1, input).digest(); }
        catch (ReceiptException failure) { throw new LearningSessionException(INVALID_INPUT); }
    }

    private static LearningReview.Progress progress(LearningForm form, int reviewed, boolean superseded) {
        require(reviewed >= 0 && reviewed <= form.items().size(), CORRUPT);
        if (superseded) {
            require(reviewed < form.items().size(), CORRUPT);
            return new LearningReview.Progress(reviewed, null, LearningReview.Status.SUPERSEDED);
        }
        UUID next = reviewed == form.items().size() ? null : form.items().get(reviewed).reference();
        return new LearningReview.Progress(reviewed, next);
    }

    private static LearningFormService.View withProgress(LearningFormService.View view, Mode mode,
                                                         int reviewed, boolean superseded) {
        return new LearningFormService.View(view.form(), view.items(), progress(view.form(), reviewed, superseded), mode);
    }

    private LearningFormService.View readForm(UUID sessionId, LearningStudyRepository.Start start) {
        var view = forms.read(sessionId);
        require(start.formId().equals(view.form().id()), CORRUPT);
        return view;
    }

    private record Observed<T>(T value, String outcome) { }

    private <T> T execute(String operation, Supplier<Observed<T>> work) {
        require(TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                && Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                    TransactionDefinition.ISOLATION_READ_COMMITTED), UNSUPPORTED_TRANSACTION);
        require(mixedCycles.size()<=1,PERSISTENCE_UNAVAILABLE);
        long started = System.nanoTime();
        String outcome = "failed";
        boolean deferred = false;
        try {
            var result = work.get();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    String outcome = switch (status) {
                        case STATUS_COMMITTED -> result.outcome();
                        case STATUS_ROLLED_BACK -> "rolled_back";
                        default -> "unknown";
                    };
                    record(operation, outcome, started);
                }
            });
            deferred = true;
            return result.value();
        } catch (LearningSessionException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (LearningScheduleException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (LearningFormException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (RateLimitExceededException failure) {
            outcome = "rate_limited";
            throw failure;
        } catch (DataAccessException failure) {
            throw DatabaseConflictException.from(failure).<RuntimeException>map(conflict -> conflict)
                    .orElseGet(() -> new LearningSessionException(PERSISTENCE_UNAVAILABLE));
        } catch (PublicationException failure) {
            if (failure.getCause() instanceof DatabaseConflictException conflict) {
                outcome = conflict.outcome();
                throw conflict;
            }
            throw new LearningSessionException(switch (failure.reason()) {
                case UNAVAILABLE -> SOURCE_UNAVAILABLE;
                case UNAUTHENTICATED -> UNAUTHENTICATED;
                case INVALID_INPUT, INVALID_CONTENT, IMAGE_UNAVAILABLE, UNSUPPORTED_VERSION -> UNSUPPORTED_VERSION;
                case STALE_PUBLICATION, COMMAND_CONFLICT -> CONFLICT;
                case TRANSACTION_NOT_ALLOWED -> UNSUPPORTED_TRANSACTION;
                case INVALID_RETAINED_REVISION -> CORRUPT;
                case PERSISTENCE_UNAVAILABLE, UNKNOWN_OUTCOME -> PERSISTENCE_UNAVAILABLE;
            });
        } catch (ContractResolutionException failure) {
            throw new LearningSessionException(switch (failure.reason()) {
                case PERSISTENCE_UNAVAILABLE -> PERSISTENCE_UNAVAILABLE;
                case BINDING_CONFLICT -> CONFLICT;
                case INVALID_STORED_BINDING, TRANSACTION_REQUIRED, INVALID_SCOPE, SCOPE_REQUIRED, SCOPE_VIOLATION -> CORRUPT;
                case REVISION_UNAVAILABLE -> SOURCE_UNAVAILABLE;
                default -> UNSUPPORTED_VERSION;
            });
        } finally {
            if (!deferred) record(operation, outcome, started);
        }
    }

    private void record(String operation, String outcome, long started) {
        try {
            Timer.builder("quizmaker.learning.study").tags("operation", operation, "outcome", outcome,
                    "strategy", mixedCycles.size()==1?"mixed":"fsrs", "version", "1").register(metrics)
                    .record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) { /* Telemetry must not change transaction semantics. */ }
    }
}

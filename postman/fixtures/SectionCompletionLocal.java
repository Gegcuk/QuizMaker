import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gegc.quizmaker.QuizMakerApplication;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.*;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshot;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.infra.policy.CanonicalPolicyFormat;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.*;

/** Creates a committed local fixture until sectioned start has a public operation. */
public final class SectionCompletionLocal {
    public static void main(String[] args) throws Exception {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        if (url == null || !url.matches("jdbc:mysql://mysql:3306/quizmaker_(?:1080|suite)_[a-f0-9]{12}\\?.+"))
            throw new IllegalStateException("A disposable #1080 catalog is required.");
        var quiz = UUID.fromString(args[0]);
        var owner = UUID.fromString(args[1]);
        try (var app = new SpringApplicationBuilder(QuizMakerApplication.class).run(
                "--spring.config.additional-location=file:/app/config/application-local.properties",
                "--spring.flyway.enabled=false", "--server.port=0", "--management.server.port=0")) {
            var sql = app.getBean(JdbcTemplate.class);
            if (!Boolean.TRUE.equals(sql.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)
                        AND creator_id=UUID_TO_BIN(?) AND title LIKE 'Local section completion %')
                    """, Boolean.class, quiz.toString(), owner.toString())))
                throw new IllegalStateException("The isolated fixture quiz is missing.");
            var principal = org.springframework.security.core.userdetails.User.withUsername(args[2])
                    .password("unused-local-fixture-value").authorities(List.of()).build();
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
            var revision = revision(quiz, owner, app.getBean(Clock.class).instant());
            app.getBean(QuizRevisionRepository.class).insert(revision);
            app.getBean(QuestionRevisionContractService.class).bind(owner, revision.id(),
                    revision.items().stream().map(item -> SupportedQuestionContracts.binding(item.question())).toList());

            var preset = BuiltInPracticePreset.REFERENCE;
            var base = app.getBean(AttemptPolicyResolver.class).resolveSectionBase(revision, preset, List.of());
            var settings = new SectionExecutionPolicyService.Settings(SectionExecutionPolicy.VERSION,
                    new SectionPolicyResolution.GlobalPolicy(base, false, null, null, SectionPolicyResolution.TimeoutScope.CLOSE_SECTION),
                    SectionExecutionPolicy.CompletionMode.SUBMIT_SECTION, List.of());
            var policy = app.getBean(SectionExecutionPolicyService.class).publish(
                    new SectionExecutionPolicyService.Command(quiz, revision.id(), UUID.randomUUID(), settings));
            var selected = revision.items().stream().map(QuizRevision.Item::id).toList();
            var binding = RevisionBinding.from(revision);
            var form = new FixedForm(UUID.randomUUID(), 1, revision.id(), List.of(
                    new FixedForm.Item(UUID.randomUUID(), selected.get(0), 0),
                    new FixedForm.Item(UUID.randomUUID(), selected.get(1), 1)));
            var pool = new CandidatePool(binding, List.of(new QuestionSelection.Item(selected.get(0), 0),
                    new QuestionSelection.Item(selected.get(1), 1)));
            app.getBean(StructuredFormMaterializer.class).materialize(owner, new StructuredFormMaterializer.Command(
                    form, policy.id(), pool, new SelectedItems(binding, selected), new Constraints(binding, List.of(), List.of())));

            var attempt = UUID.randomUUID();
            AttemptTransactions.readCommitted(app.getBean(PlatformTransactionManager.class)).executeWithoutResult(status -> {
                var lifecycle = app.getBean(AttemptLifecycleService.class);
                app.getBean(AttemptSubjectService.class).bindOrReplay(owner, AttemptSubject.authenticated(attempt, owner));
                var initial = lifecycle.initialize(attempt);
                var activation = (AttemptLifecycle.Advance) AttemptLifecycle.evaluate(
                        initial.state(), AttemptLifecycle.Event.START, AttemptLifecycle.Context.fresh());
                var started = lifecycle.save(attempt, initial.rowVersion(), activation.state());
                var snapshot = app.getBean(PolicySnapshotService.class).createOrReplaySection(owner,
                        new PolicySnapshot(UUID.randomUUID(), new CanonicalPolicyFormat().encodeSection(preset, base, Map.of())));
                app.getBean(AttemptTimingService.class).capture(snapshot, started);
                var trace = app.getBean(ExecutionTraceService.class);
                var scope = new ExecutionTrace.Scope(attempt, snapshot.id(), form.id());
                var command = UUID.randomUUID();
                trace.append(scope, new ExecutionTrace.Event(1, UUID.randomUUID(), ExecutionTrace.Type.FORM_CREATED,
                        ExecutionTrace.Actor.SYSTEM, new ExecutionTrace.Data(command, null, null, null, ExecutionTrace.ReasonCode.MATERIALIZED)));
                trace.append(scope, new ExecutionTrace.Event(1, UUID.randomUUID(), ExecutionTrace.Type.ATTEMPT_STARTED,
                        ExecutionTrace.Actor.PARTICIPANT, new ExecutionTrace.Data(command, null, initial.state(),
                        started.state(), ExecutionTrace.ReasonCode.ACCEPTED)));
                app.getBean(SectionProgressService.class).initializeTiming(attempt);
            });
            System.out.println("SECTION_COMPLETION_FIXTURE " + app.getBean(ObjectMapper.class).writeValueAsString(
                    Map.of("attemptId", attempt)));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static QuizRevision revision(UUID quiz, UUID owner, Instant now) {
        var grammar = item("A noun names a thing.", 0, now);
        var vocabulary = item("A synonym has a similar meaning.", 1, now);
        return new QuizRevision(UUID.randomUUID(), quiz, owner, 2, "Local section completion", null, now,
                List.of(grammar, vocabulary), List.of(
                new RevisionSection(UUID.randomUUID(), 1, 0, "Grammar", null, List.of(grammar.id())),
                new RevisionSection(UUID.randomUUID(), 1, 1, "Vocabulary", null, List.of(vocabulary.id()))), List.of());
    }

    private static QuizRevision.Item item(String text, int position, Instant now) {
        var kind = QuestionType.TRUE_FALSE;
        var question = new QuestionRevision(UUID.randomUUID(), UUID.randomUUID(), 1, kind, Difficulty.EASY, text,
                QuestionContracts.example(kind, QuestionContracts.View.AUTHOR).toString(), null, null, null, null,
                now, List.of());
        return new QuizRevision.Item(UUID.randomUUID(), position, question);
    }
}

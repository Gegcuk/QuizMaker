package uk.gegc.quizmaker.features.attempt.application.impl;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.attempt.application.AttemptExpiryService;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionAuthority;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionAuthority.Grant;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService.AuditedRead;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.*;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.BranchingException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAccessRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptExpiryRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubmissionRepository.Cause;
import uk.gegc.quizmaker.features.attempt.domain.repository.BranchingRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.ScenarioInspectionRepository;
import uk.gegc.quizmaker.features.quiz.application.ScenarioAuthorInspection;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraphValidationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraphValidator;
import uk.gegc.quizmaker.features.quiz.domain.repository.ScenarioExecutionSource;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import static uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.Failure.*;
import static uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.InspectionException.require;

@Service
@PreAuthorize("isAuthenticated()")
@ConditionalOnProperty(name = "quizmaker.attempts.scenario-inspection-enabled", havingValue = "true")
class ScenarioInspectionServiceImpl implements ScenarioInspectionService {
    private final ScenarioInspectionRepository store;
    private final AttemptAccessRepository attempts;
    private final BranchingRepository branches;
    private final AttemptExpiryRepository expiry;
    private final ScenarioExecutionSource scenarios;
    private final ScenarioAuthorInspection authors;
    private final List<ScenarioInspectionAuthority> authorities;
    private final ExecutionAuditService audit;
    private final AuthenticatedUserLookup users;
    private final Clock clock;
    private final MeterRegistry meters;

    ScenarioInspectionServiceImpl(ScenarioInspectionRepository store, AttemptAccessRepository attempts,
                                  BranchingRepository branches, AttemptExpiryRepository expiry,
                                  ScenarioExecutionSource scenarios, ScenarioAuthorInspection authors,
                                  List<ScenarioInspectionAuthority> authorities, ExecutionAuditService audit,
                                  AuthenticatedUserLookup users, Clock clock, MeterRegistry meters) {
        this.store = store;
        this.attempts = attempts;
        this.branches = branches;
        this.expiry = expiry;
        this.scenarios = scenarios;
        this.authors = authors;
        this.authorities = List.copyOf(authorities);
        this.audit = audit;
        this.users = users;
        this.clock = clock;
        this.meters = meters;
    }

    @Override public GraphPage graph(UUID quiz, UUID revision, int offset, int limit) {
        return read("graph", () -> {
            validatePage(offset, limit);
            var authority = authority();
            var actor = actor();
            var grant = graphGrant(authority, actor, quiz, revision);
            var head = store.graph(quiz, revision).orElseThrow(() -> new InspectionException(NOT_FOUND));
            require(head.entry() != null && supported(head.version()) && head.nodes() > 0 && head.nodes() <= 1024
                    && head.edges() >= 0 && head.edges() <= 4096 && head.nodes() == head.savedNodes()
                    && head.edges() == head.savedEdges(), EVIDENCE_UNAVAILABLE);
            int total = head.nodes() + head.edges();
            require(offset < total, INVALID_PAGE);
            int nodeLimit = Math.max(0, Math.min(limit, head.nodes() - offset));
            int edgeLimit = Math.min(limit, total - offset) - nodeLimit;
            var nodes = nodeLimit == 0 ? List.<ScenarioGraph.Node>of()
                    : store.nodes(revision, offset, nodeLimit);
            var edges = edgeLimit == 0 ? List.<Edge>of()
                    : store.edges(revision, Math.max(0, offset - head.nodes()), edgeLimit).stream().map(e ->
                            new Edge(e.id(), e.fromNodeId(), e.toNodeId(), e.authoredPosition(), e.type(),
                                    ScenarioGraphValidator.readRule(e))).toList();
            require(nodes.size() == nodeLimit && edges.size() == edgeLimit, EVIDENCE_UNAVAILABLE);
            int next = offset + nodes.size() + edges.size();
            var page = new GraphPage(revision, head.version(), head.entry(), head.nodes(), head.edges(), nodes, edges,
                    next < total ? next : null);
            return new AuditedRead<>(page, fact(grant, actor, Resource.MATERIAL, revision));
        });
    }

    @Override public HistoryPage history(UUID attempt, int offset, Integer through, int limit) {
        return read("history", () -> {
            validatePage(offset, limit);
            require((offset == 0) == (through == null), INVALID_PAGE);
            var authority = authority();
            var actor = actor();
            var binding = store.binding(attempt).orElseThrow(() -> new InspectionException(NOT_FOUND));
            var grant = requireGrant(authority.history(actor, binding.quiz(), binding.revision(), binding.assignment(),
                    binding.publication(), binding.organization(), binding.learner(), attempt));
            require(Objects.equals(grant.organization(), binding.organization()), NOT_FOUND);
            var graph = graphGrant(authority, actor, binding.quiz(), binding.revision());
            require(grant.installation().equals(graph.installation()), NOT_FOUND);
            if (graph.operatorGraphAccess()) {
                require(graph.purpose() == grant.purpose()
                        && (graph.organization() == null || graph.organization().equals(grant.organization())), NOT_FOUND);
            }

            // Resolve current grants first; branches and terminal writers already serialize on the lifecycle.
            var saved = attempts.lockBranchEvidence(attempt, binding.learner())
                    .orElseThrow(() -> new InspectionException(EVIDENCE_UNAVAILABLE));
            var assignment = saved.assignment();
            require(assignment != null && assignment.assignmentId().equals(binding.assignment())
                    && assignment.snapshotId().equals(binding.publication())
                    && Objects.equals(assignment.scope().organizationId(), binding.organization())
                    && saved.quizId().equals(binding.quiz()) && saved.revisionId().equals(binding.revision()),
                    EVIDENCE_UNAVAILABLE);
            var path = branches.head(attempt, saved.formId(), saved.revisionId(), saved.policySnapshotId());
            require(supported(path.graphVersion()) && path.formVersion() > 0 && path.formVersion() <= 768,
                    EVIDENCE_UNAVAILABLE);
            int available = Math.toIntExact(path.formVersion()) + (path.terminalReady() ? 1 : 0);
            int cut = through == null ? available : through;
            require(offset < cut && cut <= available, INVALID_PAGE);
            int count = Math.min(limit, cut - offset);
            var decisions = store.decisions(saved.formId(), offset, count);
            require(decisions.size() == count, EVIDENCE_UNAVAILABLE);
            var position = store.position(attempt, saved.formId(), saved.revisionId(), path.formVersion());
            var progress = progress(saved, path, position);
            var page = new HistoryPage(saved.quizId(), saved.revisionId(), path.graphVersion(), assignment.snapshotId(),
                    progress, saved.lifecycle().rowVersion(), path.formVersion(), cut, decisions,
                    offset + count < cut ? offset + count : null);
            return new AuditedRead<>(page, fact(grant, actor, Resource.ATTEMPT, attempt));
        });
    }

    private Progress progress(AttemptAccessRepository.Evidence saved, BranchingRepository.Head path,
                              ScenarioInspectionRepository.Position position) {
        var execution = saved.lifecycle().state().execution();
        require((execution == Execution.SUBMITTED) == (position.completion() != null), EVIDENCE_UNAVAILABLE);
        require(position.expiryReceipt() == (position.completion() == Cause.EXPIRY), EVIDENCE_UNAVAILABLE);
        return switch (execution) {
            case SUBMITTED -> completed(saved, path, position.completion());
            case CANCELLED -> Progress.CANCELLED;
            case IN_PROGRESS -> path.terminalReady() ? Progress.TERMINAL_READY
                    : waiting(saved, path, position.currentAnswered()) ? Progress.WAITING_FOR_ANSWER : Progress.IN_PROGRESS;
            case CREATED -> throw new InspectionException(EVIDENCE_UNAVAILABLE);
        };
    }

    private Progress completed(AttemptAccessRepository.Evidence saved, BranchingRepository.Head path, Cause cause) {
        if (cause == Cause.VOLUNTARY) {
            require(path.terminalReady(), EVIDENCE_UNAVAILABLE);
            return Progress.SUBMITTED;
        }
        var lifecycle = saved.lifecycle();
        var receipt = expiry.receipt(lifecycle.attemptId()).orElseThrow(() -> new InspectionException(EVIDENCE_UNAVAILABLE));
        require(receipt.version() == 1 && receipt.acknowledgement().stateVersion() == lifecycle.rowVersion()
                && receipt.deadline().equals(lifecycle.submittedAt()), EVIDENCE_UNAVAILABLE);
        return Progress.EXPIRED;
    }

    private boolean waiting(AttemptAccessRepository.Evidence saved, BranchingRepository.Head path, boolean answered) {
        if (answered) return false;
        var scenario = scenarios.readGraph(saved.contentOwnerId(), saved.quizId(), saved.revisionId());
        return ScenarioGraphValidator.compile(scenario.graph(), scenario.optionCounts())
                .select(path.currentNode(), ScenarioGraphValidator.Evidence.NO_ACCEPTED_ANSWER).isEmpty();
    }

    private Grant graphGrant(ScenarioInspectionAuthority authority, UUID actor, UUID quiz, UUID revision) {
        var grant = requireGrant(authority.graph(actor, quiz, revision));
        require(grant.operatorGraphAccess() || authors.allows(actor, quiz, revision), NOT_FOUND);
        return grant;
    }

    private Grant requireGrant(Optional<Grant> result) {
        require(result != null && result.isPresent(), NOT_FOUND);
        var grant = result.orElseThrow();
        require(grant.installation() != null && (grant.purpose() == Purpose.DISPUTE || grant.purpose() == Purpose.OPERATIONS)
                && grant.auditRetainedUntil() != null && grant.auditRetainedUntil().isAfter(clock.instant()), NOT_FOUND);
        return grant;
    }

    private ScenarioInspectionAuthority authority() {
        require(authorities.size() == 1, NOT_FOUND);
        return authorities.get(0);
    }

    private UUID actor() {
        var user = SecurityContextHolder.getContext().getAuthentication();
        require(user != null && user.isAuthenticated(), NOT_FOUND);
        return users.lockActiveUserId(user.getName()).orElseThrow(() -> new InspectionException(NOT_FOUND));
    }

    private Fact fact(Grant grant, UUID actor, Resource resource, UUID id) {
        var event = UUID.randomUUID();
        return new Fact(event, new Scope(grant.installation(), grant.organization()), actor, grant.purpose(),
                resource, id, Operation.PROTECTED_INVESTIGATION, Outcome.ACCESSED, event, 1, grant.auditRetainedUntil());
    }

    private static boolean supported(int version) { return version == 1 || version == 2; }

    private static void validatePage(int offset, int limit) {
        require(offset >= 0 && limit >= 1 && limit <= MAX_PAGE_SIZE, INVALID_PAGE);
    }

    private <T> T read(String operation, Supplier<AuditedRead<T>> action) {
        var timer = Timer.start();
        String result = "temporarily_unavailable";
        try {
            var response = audit.read(Operation.PROTECTED_INVESTIGATION, () -> {
                try { return action.get(); }
                catch (RuntimeException failure) { throw sanitized(failure); }
            });
            result = "accessed";
            return response;
        } catch (RuntimeException failure) {
            var safe = sanitized(failure);
            result = safe.failure().name().toLowerCase(Locale.ROOT);
            throw safe;
        } finally {
            try { timer.stop(Timer.builder("quizmaker.scenario.inspection").tags("operation", operation, "outcome", result).register(meters)); }
            catch (RuntimeException ignored) { /* Observability cannot interfere with protected reads. */ }
        }
    }

    private static InspectionException sanitized(RuntimeException failure) {
        if (failure instanceof InspectionException known) return new InspectionException(known.failure());
        if (failure instanceof BranchingException known) {
            return new InspectionException(known.reason() == BranchingException.Reason.RETRYABLE
                    ? TEMPORARILY_UNAVAILABLE : EVIDENCE_UNAVAILABLE);
        }
        if (failure instanceof ScenarioGraphValidationException
                || failure instanceof AttemptExpiryService.Failure expiryFailure
                && expiryFailure.reason() == AttemptExpiryService.Failure.Reason.CORRUPT
                || failure instanceof AttemptAccessException || failure instanceof IllegalArgumentException) {
            return new InspectionException(EVIDENCE_UNAVAILABLE);
        }
        return new InspectionException(TEMPORARILY_UNAVAILABLE);
    }
}

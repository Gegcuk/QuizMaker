package uk.gegc.quizmaker.features.quiz.application.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.StableResponseNormalizer;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.application.contract.ResolvedQuestionContracts;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractScore;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.features.quiz.application.QuizScenarioAuthoring;
import uk.gegc.quizmaker.features.quiz.application.QuizScenarioRevisionService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Actor;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionIntegrityException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioAuthoringException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraphValidationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraphValidator;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioPredicate;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizScenarioAuthoringRepository;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.quiz.application.impl.QuizPublicationAccess.authorized;
import static uk.gegc.quizmaker.features.quiz.application.impl.QuizPublicationAccess.principal;
import static uk.gegc.quizmaker.features.quiz.application.impl.QuizPublicationAccess.requireQuestionSources;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioAuthoringException.Reason.*;

@Service
public class QuizScenarioAuthoringService implements QuizScenarioAuthoring {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern EDGE_PATH = Pattern.compile("^edges\\[(\\d+)](.*)$");

    private final QuizPublicationRepository quizzes;
    private final QuizRevisionRepository revisions;
    private final QuestionSourceScopeRepository sources;
    private final QuizScenarioAuthoringRepository receipts;
    private final QuizScenarioRevisionService scenarios;
    private final QuestionContractRegistry registry;
    private final QuestionRevisionContractService contracts;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public QuizScenarioAuthoringService(QuizPublicationRepository quizzes, QuizRevisionRepository revisions,
            QuestionSourceScopeRepository sources, QuizScenarioAuthoringRepository receipts,
            QuizScenarioRevisionService scenarios, QuestionContractRegistry registry,
            QuestionRevisionContractService contracts, Clock clock, MeterRegistry metrics,
            PlatformTransactionManager transactions) {
        this.quizzes = quizzes;
        this.revisions = revisions;
        this.sources = sources;
        this.receipts = receipts;
        this.scenarios = scenarios;
        this.registry = registry;
        this.contracts = contracts;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public Published publish(UUID quizId, Publication command) {
        require(command != null && (command.version() == 1 || command.version() == 2) && command.baseRevisionId() != null
                && command.expectedPublicationVersion() > 0 && command.commandId() != null && command.entryNodeId() != null
                && command.nodes() != null && !command.nodes().isEmpty() && command.nodes().size() <= 1024
                && command.edges() != null && command.edges().size() <= 4096
                && command.nodes().stream().allMatch(Objects::nonNull)
                && command.edges().stream().allMatch(Objects::nonNull), INVALID_INPUT);
        return execute("publish", observeVersion -> {
            observeVersion.accept(command.version());
            return publishInTransaction(quizId, command);
        });
    }

    private Published publishInTransaction(UUID quizId, Publication command) {
        var actor = actor();
        // The ordinary publication writer holds the same quiz lock. Its head cannot change until this command commits.
        var quiz = authorized(quizzes, actor, quizId, true);
        byte[] fingerprint = fingerprint(command);
        var previous = receipts.receipt(quizId, actor.id(), command.commandId());
        if (previous.isPresent()) {
            var receipt = previous.orElseThrow();
            require(MessageDigest.isEqual(receipt.requestHash(), fingerprint), COMMAND_CONFLICT);
            var saved = readScenario(quizId, quiz.ownerId(), receipt.revisionId());
            verifySources(actor, saved.items());
            return new Published(quizId, saved.id(), saved.schemaVersion(), true);
        }

        var head = quizzes.current(quizId).orElseThrow(() -> new PublicationException(UNAVAILABLE));
        require(head.version() == command.expectedPublicationVersion()
                && head.revision().id().equals(command.baseRevisionId()), STALE_PUBLICATION);
        var base = revisions.findById(quiz.ownerId(), command.baseRevisionId())
                .filter(content -> content.quizId().equals(quizId) && content.flat())
                .orElseThrow(() -> new PublicationException(INVALID_RETAINED_REVISION));
        var content = assemble(base, command);
        verifySources(actor, content.items());
        Map<UUID, QuestionContractBinding> bindings = new LinkedHashMap<>();
        for (var item : content.items()) {
            var question = item.question();
            var binding = authorBinding(question);
            bindings.put(binding.questionRevisionId(), binding);
        }
        try {
            scenarios.publish(quiz.ownerId(), content);
        } catch (ScenarioGraphValidationException invalid) {
            throw invalid.atPath(authorPath(command, content.scenarioGraph(), invalid.path()));
        }
        contracts.bindPublication(quiz.ownerId(), content.id(), List.copyOf(bindings.values()));
        receipts.record(quizId, actor.id(), command.commandId(),
                new QuizScenarioAuthoringRepository.Receipt(content.id(), fingerprint));
        return new Published(quizId, content.id(), content.schemaVersion(), false);
    }

    private QuestionContractBinding authorBinding(QuestionRevision question) {
        try {
            var binding = SupportedQuestionContracts.binding(question);
            presentation(question, registry.resolve(binding));
            return binding;
        } catch (ContractResolutionException failure) {
            if (failure.reason() == ContractResolutionException.Reason.UNSUPPORTED_CONTRACT) {
                throw new ScenarioAuthoringException(UNSUPPORTED_QUESTION, "questions");
            }
            throw failure;
        }
    }

    private static String authorPath(Publication command, ScenarioGraph graph, String path) {
        var match = EDGE_PATH.matcher(path);
        if (match.matches()) {
            var edgeId = graph.edges().get(Integer.parseInt(match.group(1))).id();
            for (int index = 0; index < command.edges().size(); index++) {
                if (command.edges().get(index).id().equals(edgeId)) {
                    String field = switch (match.group(2)) {
                        case ".conditionVersion" -> ".condition.version";
                        case ".condition.value" -> ".condition.score";
                        case ".condition.operator" -> ".condition";
                        default -> match.group(2);
                    };
                    return "edges[" + index + "]" + field;
                }
            }
            return "edges";
        }
        if (path.startsWith("nodes[") && path.endsWith(".itemId")) {
            return path.substring(0, path.length() - ".itemId".length()) + ".questionRevisionId";
        }
        return path;
    }

    private QuizRevision assemble(QuizRevision base, Publication command) {
        var questions = base.items().stream().collect(Collectors.toMap(
                item -> item.question().id(), QuizRevision.Item::question));
        Map<UUID, QuizRevision.Item> used = new LinkedHashMap<>();
        var createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var nodes = new ArrayList<ScenarioGraph.Node>();
        try {
            for (var node : command.nodes()) {
                UUID itemId = null;
                if (node.type() == ScenarioGraph.NodeType.ITEM) {
                    var question = node.routingChoice() == null ? questions.get(node.questionRevisionId())
                            : choice(command.version(), node, createdAt, nodes.size());
                    if (question == null) throw new ScenarioAuthoringException(INVALID_SOURCE,
                            "nodes[" + nodes.size() + "].questionRevisionId");
                    itemId = used.computeIfAbsent(command.version() == 1 ? question.id() : node.id(),
                            ignored -> new QuizRevision.Item(UUID.randomUUID(), used.size(), question)).id();
                } else if (node.questionRevisionId() != null || node.routingChoice() != null) {
                    throw new ScenarioAuthoringException(INVALID_SOURCE, "nodes[" + nodes.size() + "].questionRevisionId");
                }
                nodes.add(new ScenarioGraph.Node(node.id(), nodes.size(), node.type(), itemId));
            }
            var edges = new ArrayList<ScenarioGraph.Edge>();
            Map<UUID, Integer> edgePositions = new HashMap<>();
            for (var edge : command.edges()) {
                var condition = edge.condition();
                int position = edgePositions.merge(edge.from(), 1, Integer::sum) - 1;
                if (condition != null && (condition.version() == 1
                        ? condition.score() == null || condition.predicate() != null
                        : condition.version() == 2 && command.version() == 2
                          && (condition.score() != null || condition.predicate() == null)))
                    throw new ScenarioAuthoringException(INVALID_GRAPH, "edges[" + edges.size() + "].condition");
                if (condition != null && condition.version() == 2 && command.version() == 2)
                    ScenarioPredicate.validate(condition.predicate(), "edges[" + edges.size() + "].condition.predicate");
                String encoded = condition == null ? null : encodeCondition(condition);
                edges.add(new ScenarioGraph.Edge(edge.id(), edge.from(), edge.to(), position,
                        condition == null ? ScenarioGraph.EdgeType.DEFAULT : ScenarioGraph.EdgeType.CONDITIONAL,
                        condition == null ? null : condition.version(), encoded));
            }
            var graph = new ScenarioGraph(command.version(), command.entryNodeId(), nodes, edges);
            if (used.isEmpty()) throw new ScenarioAuthoringException(INVALID_GRAPH, "nodes");
            return new QuizRevision(UUID.randomUUID(), base.quizId(), base.ownerId(), QuizRevision.SCENARIO_FORMAT,
                    base.title(), base.description(), createdAt,
                    List.copyOf(used.values()), List.of(), List.of(), graph);
        } catch (RevisionIntegrityException invalid) {
            throw new ScenarioAuthoringException(INVALID_GRAPH, "graph");
        }
    }

    private static QuestionRevision choice(int version, Node node, java.time.Instant createdAt, int index) {
        var choice = node.routingChoice();
        if (version != 2 || node.questionRevisionId() != null || choice.options() == null
                || choice.options().size() < 2 || choice.options().size() > 100)
            throw new ScenarioAuthoringException(INVALID_SOURCE, "nodes[" + index + "].routingChoice");
        var id = UUID.randomUUID();
        var content = JSON.createObjectNode();
        var labels = content.putObject("labels");
        var options = new ArrayList<QuestionRevision.Option>();
        for (var option : choice.options()) {
            labels.put(option.id().toString(), option.text());
            options.add(new QuestionRevision.Option(option.id(), option.id().toString(), options.size()));
        }
        return new QuestionRevision(id, id, QuestionRevision.ROUTING_CHOICE_FORMAT, QuestionType.MCQ_SINGLE,
                Difficulty.MEDIUM, choice.prompt(), content.toString(), null, null, null, null, createdAt, options);
    }

    private static String encodeCondition(Condition condition) {
        if (condition.version() == 2) {
            var json = new LinkedHashMap<String, Object>();
            json.put("predicate", condition.predicate());
            if (condition.priority() != null) json.put("priority", condition.priority());
            try {
                return JSON.writeValueAsString(json);
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                throw new ScenarioAuthoringException(INVALID_GRAPH, "condition.predicate");
            }
        }
        var json = JSON.createObjectNode().put("operator", "SCORE_IS")
                .put("value", condition.score() == null ? null : condition.score().name());
        if (condition.priority() != null) json.put("priority", condition.priority());
        return json.toString();
    }

    @Override
    public Preview preview(UUID quizId, UUID revisionId, List<Step> steps) {
        require(revisionId != null && steps != null && steps.size() <= 768
                && steps.stream().allMatch(Objects::nonNull), INVALID_INPUT);
        return execute("preview", observeVersion -> {
            var actor = actor();
            var quiz = authorized(quizzes, actor, quizId, false);
            require(receipts.published(quizId, revisionId), UNAVAILABLE);
            var scenario = readScenario(quizId, quiz.ownerId(), revisionId);
            observeVersion.accept(scenario.scenarioGraph().schemaVersion());
            verifySources(actor, scenario.items());
            contracts.declareScope(quiz.ownerId(), Set.of(revisionId));
            return walk(scenario, contracts.resolve(quiz.ownerId(), revisionId), steps);
        });
    }

    private static Preview walk(QuizRevision scenario, Map<UUID, ResolvedQuestionContracts> bindings, List<Step> steps) {
        var graph = scenario.scenarioGraph();
        var routes = ScenarioGraphValidator.compile(scenario);
        var nodes = graph.nodes().stream().collect(Collectors.toMap(ScenarioGraph.Node::id, node -> node));
        var questions = scenario.items().stream().collect(Collectors.toMap(QuizRevision.Item::id, QuizRevision.Item::question));
        List<UUID> path = new ArrayList<>();
        Map<UUID, Set<UUID>> selections = new HashMap<>();
        BigDecimal points = BigDecimal.ZERO;
        UUID next = graph.entryNodeId();
        int consumed = 0;
        while (true) {
            var node = nodes.get(next);
            path.add(next);
            if (node.type() == ScenarioGraph.NodeType.TERMINAL) {
                if (consumed < steps.size()) throw invalidStep(consumed);
                return new Preview(scenario.id(), List.copyOf(path), true, null);
            }
            var evidence = ScenarioGraphValidator.Evidence.NO_ACCEPTED_ANSWER;
            if (node.type() == ScenarioGraph.NodeType.ITEM) {
                var question = questions.get(node.itemId());
                var binding = bindings.get(question.id());
                require(binding != null, INVALID_RETAINED_REVISION);
                if (consumed == steps.size()) {
                    return new Preview(scenario.id(), List.copyOf(path), false,
                            new Item(node.id(), question.type(), question.questionText(), presentation(question, binding)));
                }
                var step = steps.get(consumed);
                if (!node.id().equals(step.nodeId())) throw invalidStep(consumed);
                if (step.response() != null) {
                    var sample = evaluate(question, binding, step, consumed);
                    if (sample.score() != null) {
                        points = points.add(sample.score().earned());
                        evidence = sample.score().earned().compareTo(sample.score().possible()) == 0
                                ? ScenarioGraphValidator.Evidence.FULL_CREDIT : ScenarioGraphValidator.Evidence.NOT_FULL_CREDIT;
                    } else evidence = ScenarioGraphValidator.Evidence.NOT_FULL_CREDIT;
                    if (sample.selection() != null) selections.put(next, sample.selection());
                    if (routes.extended(next)) {
                        if (!selections.keySet().containsAll(routes.selectionSources(next))) throw invalidStep(consumed);
                        next = routes.selectExtended(next, new ScenarioPredicate.Evidence(selections, points)).toNodeId();
                        consumed++;
                        continue;
                    }
                }
                if (routes.select(next, evidence).isEmpty()) throw invalidStep(consumed);
                consumed++;
            }
            next = routes.select(next, evidence).orElseThrow(
                    () -> new PublicationException(INVALID_RETAINED_REVISION)).toNodeId();
        }
    }

    private record Sample(ContractScore score, Set<UUID> selection) { }

    private static Sample evaluate(QuestionRevision question, ResolvedQuestionContracts binding, Step step, int index) {
        if (step.type() != question.type()) throw invalidStep(index);
        try {
            var normalized = StableResponseNormalizer.canonical(question.type(), step.response());
            JsonNode response = StableResponseNormalizer.bind(question, binding, normalized);
            return new Sample(question.routingChoice() ? null : binding.scoring().score(question, response),
                    ScenarioPredicate.selectedOptions(question.type(), normalized));
        } catch (ResponseAcceptanceException invalid) {
            if (invalid.reason() == ResponseAcceptanceException.Reason.INVALID_INPUT) throw invalidStep(index);
            throw new PublicationException(INVALID_RETAINED_REVISION);
        } catch (QuestionContractException | IllegalArgumentException invalid) {
            throw invalidStep(index);
        }
    }

    private static ParticipantContent presentation(QuestionRevision question, ResolvedQuestionContracts binding) {
        if (question.attachmentAssetId() != null || question.attachmentUrl() != null) {
            throw new ScenarioAuthoringException(UNSUPPORTED_QUESTION, "questions");
        }
        var content = binding.response().participantContent(question);
        if (content instanceof ParticipantContent.Hotspot
                || content instanceof ParticipantContent.Matching matching
                    && (matching.left().stream().anyMatch(option -> option.image() != null)
                        || matching.right().stream().anyMatch(option -> option.image() != null))
                || content instanceof ParticipantContent.Compliance compliance
                    && compliance.statements().stream().anyMatch(statement -> statement.image() != null)) {
            throw new ScenarioAuthoringException(UNSUPPORTED_QUESTION, "questions");
        }
        return content;
    }

    private Actor actor() {
        return quizzes.actor(principal()).orElseThrow(() -> new PublicationException(UNAVAILABLE));
    }

    private QuizRevision readScenario(UUID quizId, UUID owner, UUID revisionId) {
        return revisions.findById(owner, revisionId)
                .filter(content -> content.quizId().equals(quizId) && content.scenarioGraph() != null)
                .orElseThrow(() -> new PublicationException(INVALID_RETAINED_REVISION));
    }

    private void verifySources(Actor actor, List<QuizRevision.Item> items) {
        requireQuestionSources(sources, actor, items.stream().map(QuizRevision.Item::question)
                .filter(question -> !question.routingChoice()).map(QuestionRevision::questionId).distinct().toList());
    }

    private static ScenarioAuthoringException invalidStep(int index) {
        return new ScenarioAuthoringException(INVALID_PREVIEW_STEP, "steps[" + index + "]");
    }

    private static byte[] fingerprint(Publication command) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(command));
        } catch (NoSuchAlgorithmException | com.fasterxml.jackson.core.JsonProcessingException impossible) {
            throw new IllegalStateException("Scenario command encoding failed", impossible);
        }
    }

    private <T> T execute(String operation, Function<IntConsumer, T> action) {
        require(!TransactionSynchronizationManager.isActualTransactionActive(), TRANSACTION_NOT_ALLOWED);
        Timer.Sample timer = Timer.start();
        String outcome = "failed";
        class Failure { RuntimeException known; String version = "unknown"; }
        var failure = new Failure();
        try {
            T result = transaction.execute(status -> {
                try {
                    return action.apply(version -> failure.version = switch (version) {
                        case 1 -> "1";
                        case 2 -> "2";
                        default -> "unknown";
                    });
                } catch (RuntimeException rejected) {
                    failure.known = safeFailure(operation, rejected);
                    throw failure.known;
                }
            });
            outcome = result instanceof Published published && published.replayed() ? "replayed" : "success";
            return result;
        } catch (RuntimeException rejected) {
            var reported = rejected == failure.known ? failure.known
                    : new PublicationException(operation.equals("publish") ? UNKNOWN_OUTCOME : PERSISTENCE_UNAVAILABLE);
            outcome = reported instanceof PublicationException publication
                    ? publication.reason().name().toLowerCase(Locale.ROOT) : "invalid_content";
            throw reported;
        } finally {
            try {
                timer.stop(Timer.builder("quiz.scenario.authoring").tags("version", failure.version, "operation", operation,
                        "outcome", outcome).register(metrics));
            } catch (RuntimeException ignored) { /* Metrics must not alter the outcome. */ }
        }
    }

    private static RuntimeException safeFailure(String operation, RuntimeException failure) {
        if (failure instanceof PublicationException) return failure;
        if (operation.equals("publish")
                && (failure instanceof ScenarioAuthoringException || failure instanceof ScenarioGraphValidationException)) {
            return failure;
        }
        if (failure instanceof ScenarioAuthoringException rejected && rejected.reason() == INVALID_PREVIEW_STEP) return failure;
        if (failure instanceof DatabaseConflictException || failure instanceof DataAccessException
                || failure instanceof TransactionException)
            return PublicationException.persistenceUnavailable(failure);
        if (failure instanceof ContractResolutionException rejected
                && rejected.reason() == ContractResolutionException.Reason.PERSISTENCE_UNAVAILABLE)
            return new PublicationException(PERSISTENCE_UNAVAILABLE);
        if (failure instanceof RevisionIntegrityException invalid
                && invalid.reason() == RevisionIntegrityException.Reason.PERSISTENCE_UNAVAILABLE)
            return new PublicationException(PERSISTENCE_UNAVAILABLE);
        return new PublicationException(INVALID_RETAINED_REVISION);
    }
}

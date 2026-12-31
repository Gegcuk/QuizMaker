package uk.gegc.quizmaker.features.tag.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionBulkUpdateRepository;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Actor;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.tag.application.TopicAccess;
import uk.gegc.quizmaker.features.tag.application.TopicScopeAuthority;
import uk.gegc.quizmaker.features.tag.application.TopicService;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag.*;
import uk.gegc.quizmaker.features.tag.domain.repository.TopicRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.tag.domain.model.TopicTag.Error.*;

@Service
public class TopicServiceImpl implements TopicService {
    private final TopicRepository topics;
    private final QuestionBulkUpdateRepository questions;
    private final AuthenticatedUserLookup users;
    private final QuizPublicationRepository authors;
    private final List<TopicScopeAuthority> providers;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;

    public TopicServiceImpl(TopicRepository topics, QuestionBulkUpdateRepository questions,
                            AuthenticatedUserLookup users, QuizPublicationRepository authors,
                            List<TopicScopeAuthority> providers, PlatformTransactionManager manager, MeterRegistry metrics) {
        this.topics = topics;
        this.questions = questions;
        this.users = users;
        this.authors = authors;
        this.providers = List.copyOf(providers);
        this.metrics = metrics;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override public UUID create(Kind kind, UUID scopeId, String name, UUID commandId) {
        if (commandId == null) throw new Failure(INVALID);
        String display = TopicTag.displayName(name);
        return run("create", kind, actor -> {
            var scope = Scope.requested(kind, scopeId, actor.id());
            authorize(actor, Set.of(scope), Action.CREATE);
            var receipt = topics.creation(actor.id(), commandId);
            if (receipt.isEmpty()) {
                var tag = new TopicTag(UUID.randomUUID(), scope, display, 1, false);
                if (topics.insert(actor.id(), commandId, tag)) return tag.id();
                receipt = topics.creation(actor.id(), commandId);
            }
            return receipt.filter(saved -> scope.equals(saved.scope()) && display.equals(saved.originalName()))
                    .orElseThrow(() -> new Failure(CONFLICT)).id();
        });
    }

    @Override public TopicTag read(UUID id) {
        return run("read", actor -> authorizedTag(actor, id, Action.USE));
    }

    @Override public List<TopicTag> list(Kind kind, UUID scopeId, String prefix, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || page > Integer.MAX_VALUE / size) throw new Failure(INVALID);
        String key = prefix == null || prefix.isEmpty() ? "" : TopicTag.key(prefix);
        return run("list", kind, actor -> {
            var scope = Scope.requested(kind, scopeId, actor.id());
            authorize(actor, Set.of(scope), Action.USE);
            return topics.page(scope, key, page * size, size);
        });
    }

    @Override public TopicTag rename(UUID id, long expectedVersion, String name) {
        return edit(id, expectedVersion, TopicTag.displayName(name), Action.RENAME);
    }

    @Override public TopicTag retire(UUID id, long expectedVersion) {
        return edit(id, expectedVersion, null, Action.RETIRE);
    }

    private TopicTag edit(UUID id, long expected, String name, Action action) {
        if (expected < 1) throw new Failure(INVALID);
        return run(action.name().toLowerCase(Locale.ROOT), actor -> {
            var current = authorizedTag(actor, id, action);
            boolean retiring = action == Action.RETIRE;
            if (current.version() != expected || current.retired()) throw new Failure(CONFLICT);
            var changed = new TopicTag(id, current.scope(), retiring ? current.name() : name, expected + 1, retiring);
            topics.update(changed);
            return changed;
        });
    }

    @Override public List<TopicTag> bindings(UUID questionId) {
        return run("bindings", actor -> {
            lockQuestion(actor, questionId);
            var saved = topics.bindings(questionId);
            authorize(actor, scopes(saved), Action.USE);
            return saved;
        });
    }

    @Override public List<TopicTag> replace(UUID questionId, List<UUID> expected, List<UUID> topicsWanted) {
        var before = TopicTag.ids(expected);
        var after = TopicTag.ids(topicsWanted);
        return run("replace", actor -> {
            lockQuestion(actor, questionId);
            var current = topics.bindings(questionId);
            var actual = current.stream().map(TopicTag::id).collect(Collectors.toSet());
            var union = new HashSet<>(actual);
            union.addAll(after);
            var locked = topics.lockTags(union);
            if (locked.size() != union.size()) throw new Failure(UNAVAILABLE);
            authorize(actor, scopes(locked), Action.USE);
            if (!actual.equals(before) && !actual.equals(after)) throw new Failure(CONFLICT);
            // A retained draft may keep an archived reference but never re-add it.
            var added = new HashSet<>(after);
            added.removeAll(actual);
            if (locked.stream().anyMatch(tag -> tag.retired() && added.contains(tag.id()))) throw new Failure(CONFLICT);
            actual.removeAll(after);
            topics.change(questionId, actual, added);
            return locked.stream().filter(t -> after.contains(t.id())).toList();
        });
    }

    private void lockQuestion(Actor actor, UUID questionId) {
        if (questionId == null) throw new Failure(INVALID);
        if (!actor.permissions().contains("QUESTION_UPDATE")) throw new Failure(UNAVAILABLE);
        // Same lock order as bulk edits and publication. Never attach a private topic to a foreign source.
        var memberships = questions.memberships(questionId, false);
        var owners = questions.activeQuizOwners(memberships, true);
        if (owners.stream().anyMatch(owner -> !actor.id().equals(owner))) throw new Failure(UNAVAILABLE);
        if (!memberships.equals(questions.memberships(questionId, true))) throw new Failure(CONFLICT);
        var question = questions.question(questionId, true).orElseThrow(() -> new Failure(UNAVAILABLE));
        if (!actor.id().equals(question.confirmedOwner())) throw new Failure(UNAVAILABLE);
        if (!memberships.equals(questions.memberships(questionId, false))) throw new Failure(CONFLICT);
        if (!actor.permissions().contains("TAG_READ") && !actor.permissions().contains("TAG_ADMIN"))
            throw new Failure(UNAVAILABLE);
    }

    private TopicTag authorizedTag(Actor actor, UUID id, Action action) {
        if (id == null) throw new Failure(INVALID);
        var tag = topics.find(id, action != Action.USE).orElseThrow(() -> new Failure(UNAVAILABLE));
        authorize(actor, Set.of(tag.scope()), action);
        return tag;
    }

    private void authorize(Actor actor, Set<Scope> scopes, Action action) {
        if (!TopicAccess.allowed(actor, scopes, action, providers)) throw new Failure(UNAVAILABLE);
    }

    private static Set<Scope> scopes(List<TopicTag> tags) {
        return tags.stream().map(TopicTag::scope).collect(Collectors.toSet());
    }

    private <T> T run(String operation, Function<Actor, T> work) {
        return run(operation, null, work);
    }

    private <T> T run(String operation, Kind requested, Function<Actor, T> work) {
        var timer = Timer.start();
        String scope = requested == null ? "unspecified" : requested.name();
        String outcome = "failed";
        try {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth == null || !auth.isAuthenticated() || new AuthenticationTrustResolverImpl().isAnonymous(auth))
                throw new Failure(UNAUTHENTICATED);
            if (TransactionSynchronizationManager.isActualTransactionActive()) throw new Failure(OFFLINE);
            var result = transaction.execute(status -> {
                try {
                    var id = users.lockActiveUserId(auth.getName()).orElseThrow(() -> new Failure(UNAVAILABLE));
                    return work.apply(authors.actorById(id).orElseThrow(() -> new Failure(UNAVAILABLE)));
                } catch (DuplicateKeyException | ConcurrencyFailureException conflict) {
                    throw new Failure(CONFLICT);
                } catch (Failure denied) {
                    throw denied;
                } catch (RuntimeException unavailable) {
                    throw new Failure(OFFLINE);
                }
            });
            if (result instanceof TopicTag tag) scope = tag.scope().kind().name();
            if (requested == null && result instanceof List<?> tags && !tags.isEmpty()) {
                var kinds = tags.stream().filter(TopicTag.class::isInstance).map(TopicTag.class::cast)
                        .map(t -> t.scope().kind()).distinct().toList();
                scope = kinds.size() == 1 ? kinds.get(0).name() : "mixed";
            }
            outcome = "success";
            return result;
        } catch (Failure failure) {
            outcome = failure.error().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (RuntimeException failure) {
            throw new Failure(OFFLINE);
        } finally {
            try { timer.stop(metrics.timer("quizmaker.topic.duration", "operation", operation, "scope", scope, "outcome", outcome)); }
            catch (RuntimeException ignored) { /* Metrics cannot change the command outcome. */ }
        }
    }
}

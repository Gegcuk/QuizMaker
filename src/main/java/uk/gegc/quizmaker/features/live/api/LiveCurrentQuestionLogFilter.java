package uk.gegc.quizmaker.features.live.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.helpers.MessageFormatter;
import org.springframework.http.server.RequestPath;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

/** Drops messages containing the current question's private route identifiers before they reach appenders. */
final class LiveCurrentQuestionLogFilter extends TurboFilter {
    private static final PathPattern QUESTION =
            PathPatternParser.defaultInstance.parse(LiveCurrentQuestionController.PATH);
    private static final Scope UNPROTECTED = () -> {};
    private final ThreadLocal<List<String>> identifiers = new ThreadLocal<>();

    void register() {
        var context = (LoggerContext) LoggerFactory.getILoggerFactory();
        setContext(context);
        start();
        context.addTurboFilter(this);
    }

    void unregister() {
        ((LoggerContext) getContext()).getTurboFilterList().remove(this);
        stop();
    }

    Scope protect(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (!uri.startsWith(contextPath + LiveAdmissionController.PREFIX + "/")) return UNPROTECTED;

        PathPattern.PathMatchInfo match;
        try {
            match = QUESTION.matchAndExtract(RequestPath.parse(uri, contextPath).pathWithinApplication());
        } catch (IllegalArgumentException invalidPath) {
            return UNPROTECTED;
        }
        if (match == null) return UNPROTECTED;
        var previous = identifiers.get();
        var protectedValues = Stream.concat(
                Stream.of(uri.toLowerCase(Locale.ROOT)),
                Stream.of(match.getUriVariables().get("sessionId"), match.getUriVariables().get("itemId"))
                        .filter(LiveCurrentQuestionLogFilter::isUuid)
                        .map(value -> value.toLowerCase(Locale.ROOT)))
                .toList();
        identifiers.set(protectedValues);
        return () -> {
            if (previous == null) identifiers.remove();
            else identifiers.set(previous);
        };
    }

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String message, Object[] arguments,
                              Throwable failure) {
        if (message == null && failure == null) return FilterReply.NEUTRAL;
        var values = identifiers.get();
        if (values == null) return FilterReply.NEUTRAL;
        var formatted = arguments == null ? message : MessageFormatter.arrayFormat(message, arguments).getMessage();
        return containsIdentifier(formatted, values) || failure != null && containsIdentifier(failure.getMessage(), values)
                ? FilterReply.DENY : FilterReply.NEUTRAL;
    }

    private static boolean containsIdentifier(String message, List<String> values) {
        if (message == null) return false;
        String lower = message.toLowerCase(Locale.ROOT);
        return values.stream().anyMatch(lower::contains);
    }

    private static boolean isUuid(String value) {
        if (value.length() != 36) return false;
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    interface Scope extends AutoCloseable {
        @Override void close();
    }
}

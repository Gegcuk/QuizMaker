package uk.gegc.quizmaker.features.live.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.helpers.MessageFormatter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.convert.ConversionException;
import org.springframework.core.convert.ConversionService;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Drops messages containing the current question's private route identifiers before they reach appenders. */
final class LiveCurrentQuestionLogFilter extends TurboFilter {
    private static final PathPattern QUESTION =
            PathPatternParser.defaultInstance.parse(LiveCurrentQuestionController.PATH);
    private static final Scope UNPROTECTED = () -> {};
    private final ThreadLocal<List<String>> identifiers = new ThreadLocal<>();
    private final ObjectProvider<ConversionService> mvcConversionService;

    LiveCurrentQuestionLogFilter(ObjectProvider<ConversionService> mvcConversionService) {
        this.mvcConversionService = mvcConversionService;
    }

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

    Scope protect(String requestUri, PathContainer path) {
        if (path == null) return UNPROTECTED;
        var match = QUESTION.matchAndExtract(path);
        if (match == null) return UNPROTECTED;

        var variables = match.getUriVariables();
        var decodedIds = List.of(variables.get("sessionId"), variables.get("itemId"));
        var protectedValues = new ArrayList<String>();
        protectedValues.add(requestUri);
        for (var element : path.elements()) {
            if (element instanceof PathContainer.PathSegment segment && decodedIds.contains(segment.valueToMatch())) {
                var uuid = bindUuid(segment.valueToMatch());
                if (uuid != null) {
                    protectedValues.add(segment.value().split(";", 2)[0]);
                    protectedValues.add(segment.valueToMatch().trim());
                    protectedValues.add(uuid.toString());
                }
            }
        }
        var previous = identifiers.get();
        identifiers.set(protectedValues.stream()
                .map(value -> value.toLowerCase(Locale.ROOT))
                .distinct()
                .toList());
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

    private UUID bindUuid(String value) {
        try {
            return mvcConversionService.getObject().convert(value, UUID.class);
        } catch (ConversionException invalid) {
            return null;
        }
    }

    interface Scope extends AutoCloseable {
        @Override void close();
    }
}

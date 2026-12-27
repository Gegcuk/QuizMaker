package uk.gegc.quizmaker.features.assignment.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.helpers.MessageFormatter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.RequestPath;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/** Keeps accommodation route identifiers out of authentication and MVC diagnostics. */
@Configuration(proxyBeanMethods = false)
class AssignmentAccommodationRequestPrivacy {
    private static final PathPattern COLLECTION = PathPatternParser.defaultInstance.parse(AssignmentAccommodationController.PATH);
    private static final PathPattern GRANT = PathPatternParser.defaultInstance.parse(AssignmentAccommodationController.PATH + "/{grantId}/**");

    @Bean(initMethod = "register", destroyMethod = "unregister")
    AccommodationLogs accommodationLogs() { return new AccommodationLogs(); }

    @Bean
    FilterRegistrationBean<Filter> accommodationRequestPrivacyFilter(AccommodationLogs logs) {
        // Keep the route protected when feature flags are off as clients may still retry an earlier command.
        Filter filter = (request, response, chain) -> {
            var identifiers = request instanceof HttpServletRequest http ? identifiers(http) : List.<String>of();
            if (identifiers.isEmpty()) {
                chain.doFilter(request, response);
                return;
            }
            var previous = logs.current.get();
            logs.current.set(identifiers);
            try {
                chain.doFilter(request, response);
            } finally {
                if (previous == null) logs.current.remove();
                else logs.current.set(previous);
            }
        };
        var registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        registration.setDispatcherTypes(EnumSet.allOf(DispatcherType.class));
        return registration;
    }

    private static List<String> identifiers(HttpServletRequest request) {
        Object previous = request.getAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE);
        try {
            if (request.getDispatcherType() == DispatcherType.ERROR
                    && request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) instanceof String origin) {
                var originalPath = RequestPath.parse(origin, request.getContextPath()).pathWithinApplication();
                var original = identifiers(origin, originalPath);
                if (!original.isEmpty()) return original;
            }
            var path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
            var values = identifiers(request.getRequestURI(), path);
            if (values.isEmpty() || request.getQueryString() == null || request.getQueryString().isBlank()) return values;
            var protectedValues = new ArrayList<>(values);
            protectedValues.add(request.getQueryString().toLowerCase(Locale.ROOT));
            for (String name : List.of("learnerId", "cursor")) {
                var parameters = request.getParameterValues(name);
                if (parameters == null) continue;
                for (String value : parameters) {
                    if (value.length() >= 16) protectedValues.add(value.toLowerCase(Locale.ROOT));
                }
            }
            return protectedValues;
        } catch (IllegalArgumentException malformedPath) {
            return List.of(); // The normal firewall handles malformed paths.
        } finally {
            request.setAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE, previous);
        }
    }

    private static List<String> identifiers(String uri, PathContainer path) {
        var match = GRANT.matchAndExtract(path);
        if (match == null) match = COLLECTION.matchAndExtract(path);
        if (match == null) return List.of();

        var values = new ArrayList<>(List.of(uri, path.value()));
        for (String id : match.getUriVariables().values()) {
            // A short malformed segment must not suppress unrelated diagnostics.
            if (id.length() == 36) values.add(id);
        }
        return values.stream().map(value -> value.toLowerCase(Locale.ROOT)).distinct().toList();
    }

    static final class AccommodationLogs extends TurboFilter {
        private final ThreadLocal<List<String>> current = new ThreadLocal<>();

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

        @Override
        public FilterReply decide(Marker marker, Logger logger, Level level, String message,
                                  Object[] arguments, Throwable failure) {
            var identifiers = current.get();
            if (identifiers == null) return FilterReply.NEUTRAL;
            var formatted = MessageFormatter.arrayFormat(message, arguments);
            if (containsIdentifier(formatted.getMessage(), identifiers)) return FilterReply.DENY;
            var cause = failure == null ? formatted.getThrowable() : failure;
            return cause != null && containsIdentifier(ThrowableProxyUtil.asString(new ThrowableProxy(cause)), identifiers)
                    ? FilterReply.DENY : FilterReply.NEUTRAL;
        }

        private static boolean containsIdentifier(String message, List<String> identifiers) {
            if (message == null) return false;
            var normalized = message.toLowerCase(Locale.ROOT);
            return identifiers.stream().anyMatch(normalized::contains);
        }
    }
}

package uk.gegc.quizmaker.features.recording.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.helpers.MessageFormatter;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService;

/** Scope redaction before authentication and DispatcherServlet, including rejected upload query strings. */
@Configuration(proxyBeanMethods = false)
@Conditional(RecordingRequestPrivacy.Enabled.class)
class RecordingRequestPrivacy {
    private static final PathPattern PATH = PathPatternParser.defaultInstance.parse(RecordingStatusController.PATH);
    private static final PathPattern UPLOAD = PathPatternParser.defaultInstance.parse(RecordingUploadController.PATH);

    static class Enabled extends AnyNestedCondition {
        Enabled() { super(ConfigurationPhase.PARSE_CONFIGURATION); }

        @ConditionalOnProperty(name = RecordingStatusService.ENABLED, havingValue = "true")
        static class Status { }

        @ConditionalOnProperty(name = RecordingUploadController.ENABLED, havingValue = "true")
        static class Upload { }
    }

    @Bean(initMethod = "register", destroyMethod = "unregister")
    RecordingLogs recordingLogs() { return new RecordingLogs(); }

    @Bean
    FilterRegistrationBean<Filter> recordingRequestPrivacyFilter(RecordingLogs logs) {
        Filter filter = (request, response, chain) -> {
            var match = request instanceof HttpServletRequest http ? match(http) : null;
            if (match == null) {
                chain.doFilter(request, response);
                return;
            }
            var previous = logs.current.get();
            logs.current.set(new PrivatePath(((HttpServletRequest) request).getRequestURI(),
                    match.getUriVariables().get("recordingId")));
            try {
                chain.doFilter(request, response);
            } finally {
                if (previous == null) logs.current.remove();
                else logs.current.set(previous);
            }
        };
        var registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return registration;
    }

    private static PathPattern.PathMatchInfo match(HttpServletRequest request) {
        var previous = request.getAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE);
        try {
            var path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
            var status = PATH.matchAndExtract(path);
            return status != null ? status : UPLOAD.matchAndExtract(path);
        } catch (IllegalArgumentException malformed) {
            return null; // Leave malformed paths to the firewall.
        } finally {
            request.setAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE, previous);
        }
    }

    private record PrivatePath(String uri, String id) {
        private static final int UUID_TEXT_LENGTH = 36;

        boolean appearsIn(String logger, String text) {
            if (text == null) return false;
            if (text.contains(uri)) return true;
            if (id == null) return text.contains(RecordingUploadController.PATH);
            // Security logs the decoded path without the context prefix. Never match a short
            // malformed segment against unrelated security diagnostics.
            boolean securityId = logger.startsWith("org.springframework.security.") && id.length() == UUID_TEXT_LENGTH;
            return (securityId || logger.startsWith("org.springframework.web.")) && text.contains(id);
        }
    }

    static final class RecordingLogs extends TurboFilter {
        private final ThreadLocal<PrivatePath> current = new ThreadLocal<>();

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
            var path = current.get();
            if (path == null) return FilterReply.NEUTRAL;
            var text = arguments == null ? message : MessageFormatter.arrayFormat(message, arguments).getMessage();
            return path.appearsIn(logger.getName(), text)
                    || failure != null && path.appearsIn(logger.getName(), failure.getMessage())
                    ? FilterReply.DENY : FilterReply.NEUTRAL;
        }
    }
}

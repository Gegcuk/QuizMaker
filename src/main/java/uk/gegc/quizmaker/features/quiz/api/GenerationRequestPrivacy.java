package uk.gegc.quizmaker.features.quiz.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import uk.gegc.quizmaker.features.quiz.application.generation.GenerationDiagnostics;

import java.io.IOException;
import java.util.List;
import java.util.stream.Stream;

/** Protect binding failures before MVC can render the exception or the request body at DEBUG. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public final class GenerationRequestPrivacy implements Filter {
    private static final List<PathPattern> ROUTES = Stream.of("generate-from-text", "generate-from-upload",
                    "generate-from-document", "generation-status/{jobId}", "generation-jobs")
            .map(path -> PathPatternParser.defaultInstance.parse("/api/v1/quizzes/" + path)).toList();

    private final GenerationLogs logs = new GenerationLogs();

    @PostConstruct
    void register() {
        var context = (LoggerContext) LoggerFactory.getILoggerFactory();
        logs.setContext(context);
        logs.start();
        context.addTurboFilter(logs);
    }

    @PreDestroy
    void unregister() {
        ((LoggerContext) logs.getContext()).getTurboFilterList().remove(logs);
        logs.stop();
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (!(request instanceof HttpServletRequest http) || !matches(http)) {
            chain.doFilter(request, response);
            return;
        }
        try (var ignored = GenerationDiagnostics.protect()) {
            chain.doFilter(request, response);
        }
    }

    private static boolean matches(HttpServletRequest request) {
        Object previous = request.getAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE);
        try {
            var path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
            return ROUTES.stream().anyMatch(route -> route.matches(path));
        } catch (IllegalArgumentException malformed) {
            return false;
        } finally {
            request.setAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE, previous);
        }
    }

    // Reject before formatting. Throwable messages, causes and suppressed SQL errors are all untrusted.
    private static final class GenerationLogs extends TurboFilter {
        @Override
        public FilterReply decide(Marker marker, Logger logger, Level level, String message,
                                  Object[] arguments, Throwable failure) {
            if (!GenerationDiagnostics.active()) return FilterReply.NEUTRAL;
            String name = logger.getName();
            boolean exception = failure != null || (arguments != null && arguments.length > 0
                    && arguments[arguments.length - 1] instanceof Throwable);
            if (exception && (name.startsWith("uk.gegc.quizmaker.") || name.startsWith("org.springframework.")
                    || name.startsWith("org.hibernate."))) return FilterReply.DENY;
            if (name.startsWith("org.springframework.web.") || name.startsWith("org.springframework.ai.")
                    || name.startsWith("org.springframework.jdbc.") || name.startsWith("org.springframework.orm.")
                    || name.startsWith("org.springframework.transaction.") || name.startsWith("org.hibernate.orm.jdbc.")
                    || name.startsWith("org.hibernate.engine.jdbc.") || name.startsWith("org.hibernate.event.internal.")
                    || name.startsWith("org.hibernate.internal.util.EntityPrinter")) return FilterReply.DENY;
            return FilterReply.NEUTRAL;
        }
    }
}

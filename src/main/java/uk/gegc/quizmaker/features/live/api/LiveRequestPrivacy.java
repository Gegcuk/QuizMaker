package uk.gegc.quizmaker.features.live.api;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.ConversionService;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.WebUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;

import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.GRANT_HEADER;
import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.PREFIX;
import static uk.gegc.quizmaker.features.live.api.LiveResumeController.CURSOR_HEADER;

@Configuration(proxyBeanMethods = false)
class LiveRequestPrivacy {
    private static final String VERSION_PARAMETER = "version";
    private static final String REDACTED = "[redacted]";
    private static final PathPattern LIVE_SESSIONS = PathPatternParser.defaultInstance.parse(PREFIX + "/**");
    private static final PathPattern PARTICIPANT_ROSTER = PathPatternParser.defaultInstance.parse(PREFIX + "/{sessionId}/roster");
    private static final PathPattern HOST_ROSTER = PathPatternParser.defaultInstance.parse(PREFIX + "/{sessionId}/host/{quizId}/roster");
    private static final PathPattern PARTICIPANT_STREAM =
            PathPatternParser.defaultInstance.parse(LiveEventStreamController.PARTICIPANT);
    private static final PathPattern HOST_STREAM =
            PathPatternParser.defaultInstance.parse(LiveEventStreamController.HOST);

    @Bean
    FilterRegistrationBean<Filter> liveRequestPrivacyFilter(LiveCurrentQuestionLogFilter questionLogs) {
        Filter filter = (request, response, chain) -> {
            if (request instanceof HttpServletRequest http) {
                var path = applicationPath(http);
                try (var ignored = questionLogs.protect(http.getRequestURI(), path)) {
                    chain.doFilter(protect(http, path), response);
                }
            } else {
                chain.doFilter(request, response);
            }
        };
        var registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        registration.setDispatcherTypes(EnumSet.allOf(DispatcherType.class));
        return registration;
    }

    @Bean(initMethod = "register", destroyMethod = "unregister")
    LiveCurrentQuestionLogFilter liveCurrentQuestionLogFilter(
            @Qualifier("mvcConversionService") ObjectProvider<ConversionService> mvcConversionService) {
        return new LiveCurrentQuestionLogFilter(mvcConversionService);
    }

    private static HttpServletRequest protect(HttpServletRequest request, PathContainer path) {
        boolean grant = request.getHeader(GRANT_HEADER) != null;
        boolean cursor = request.getHeader(CURSOR_HEADER) != null;
        boolean bearer = request.getHeader(HttpHeaders.AUTHORIZATION) != null;
        boolean query = request.getQueryString() != null;
        if (!grant && !cursor && !bearer && !query) return request;
        boolean redactAuthorization = bearer && (path == null || LIVE_SESSIONS.matches(path));
        boolean redactVersion = query && (path == null || PARTICIPANT_ROSTER.matches(path) || HOST_ROSTER.matches(path));
        boolean redactStreamQuery = query && path != null && (PARTICIPANT_STREAM.matches(path) || HOST_STREAM.matches(path));
        return grant || cursor || redactAuthorization || redactVersion || redactStreamQuery
                ? new ProtectedRequest(request, redactAuthorization, redactVersion, redactStreamQuery) : request;
    }

    private static PathContainer applicationPath(HttpServletRequest request) {
        Object previousPath = request.getAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE);
        try {
            return ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
        } catch (IllegalArgumentException invalidPath) {
            // Mask diagnostics for malformed paths and let the normal firewall and routing handle them.
            return null;
        } finally {
            request.setAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE, previousPath);
        }
    }

    static String grant(HttpServletRequest request) {
        var protectedRequest = WebUtils.getNativeRequest(request, ProtectedRequest.class);
        return protectedRequest == null ? singleHeader(request, GRANT_HEADER, null) : protectedRequest.grant;
    }

    static String cursor(HttpServletRequest request) {
        var protectedRequest = WebUtils.getNativeRequest(request, ProtectedRequest.class);
        return protectedRequest == null ? singleHeader(request, CURSOR_HEADER, "") : protectedRequest.cursor;
    }

    private static String singleHeader(HttpServletRequest request, String name, String duplicate) {
        var headers = request.getHeaders(name);
        if (headers == null || !headers.hasMoreElements()) return null;
        String value = headers.nextElement();
        return headers.hasMoreElements() ? duplicate : value;
    }

    private static final class ProtectedRequest extends HttpServletRequestWrapper {
        private final String grant;
        private final String cursor;
        private final boolean redactAuthorization;
        private final boolean redactVersion;
        private final boolean redactStreamQuery;

        private ProtectedRequest(HttpServletRequest request, boolean redactAuthorization, boolean redactVersion,
                                 boolean redactStreamQuery) {
            super(request);
            this.grant = grant(request);
            this.cursor = cursor(request);
            this.redactAuthorization = redactAuthorization;
            this.redactVersion = redactVersion;
            this.redactStreamQuery = redactStreamQuery;
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            // DispatcherServlet formats enumerated headers when detailed logging is enabled.
            var names = super.getHeaderNames();
            if (names == null) return null;
            return Collections.enumeration(Collections.list(names).stream()
                    .filter(name -> !privateHeader(name)).toList());
        }

        @Override public String getHeader(String name) {
            // JwtAuthenticationFilter reads Authorization directly by name.
            return privateLiveHeader(name) ? null : super.getHeader(name);
        }

        @Override public Enumeration<String> getHeaders(String name) {
            return privateHeader(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
        }

        @Override public int getIntHeader(String name) {
            return privateHeader(name) ? -1 : super.getIntHeader(name);
        }

        @Override public long getDateHeader(String name) {
            return privateHeader(name) ? -1 : super.getDateHeader(name);
        }

        @Override public String getQueryString() {
            String query = super.getQueryString();
            return (redactVersion || redactStreamQuery) && query != null ? REDACTED : query;
        }

        @Override public Map<String, String[]> getParameterMap() {
            if (redactStreamQuery) return Map.of();
            // MVC formats this map for detailed logs. Direct lookup still supplies the paging input.
            var original = super.getParameterMap();
            if (!redactVersion || !original.containsKey(VERSION_PARAMETER)) return original;
            var visible = new LinkedHashMap<>(original);
            visible.remove(VERSION_PARAMETER);
            return Collections.unmodifiableMap(visible);
        }

        @Override public Enumeration<String> getParameterNames() {
            return redactVersion || redactStreamQuery ? Collections.enumeration(getParameterMap().keySet()) : super.getParameterNames();
        }

        private boolean privateHeader(String name) {
            return privateLiveHeader(name) || redactAuthorization && HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name);
        }

        private static boolean privateLiveHeader(String name) {
            return GRANT_HEADER.equalsIgnoreCase(name) || CURSOR_HEADER.equalsIgnoreCase(name);
        }

    }
}

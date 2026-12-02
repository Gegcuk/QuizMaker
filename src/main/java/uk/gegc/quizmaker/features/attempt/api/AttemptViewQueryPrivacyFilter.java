package uk.gegc.quizmaker.features.attempt.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Protects the private readback selector in the request line and optional parameter diagnostics. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AttemptViewQueryPrivacyFilter extends OncePerRequestFilter {
    static final String READBACK_ITEM = "readbackItemId";
    private static final String RAW_READBACK = AttemptViewQueryPrivacyFilter.class.getName() + ".rawReadback";
    private static final String REDACTED = "[redacted]";
    private static final PathPattern ATTEMPT_VIEW = PathPatternParser.defaultInstance.parse("/api/v2/attempts/{attemptId}");

    static String[] readbackParameters(HttpServletRequest request) {
        return request.getAttribute(RAW_READBACK) instanceof String[] raw ? raw : request.getParameterValues(READBACK_ITEM);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod())) return true;
        var previousPath = request.getAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE);
        try {
            return !ATTEMPT_VIEW.matches(ServletRequestPathUtils.parseAndCache(request).pathWithinApplication());
        } catch (IllegalArgumentException invalidPath) {
            return false;
        } finally {
            request.setAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE, previousPath);
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var raw = request.getParameterValues(READBACK_ITEM);
        var masked = raw == null ? null : new String[raw.length];
        if (masked != null) Arrays.fill(masked, REDACTED);
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public String getQueryString() {
                return super.getQueryString() == null ? null : REDACTED;
            }

            @Override public Object getAttribute(String name) {
                return RAW_READBACK.equals(name) ? raw : super.getAttribute(name);
            }

            @Override public String getParameter(String name) {
                return READBACK_ITEM.equals(name) && masked != null ? REDACTED : super.getParameter(name);
            }

            @Override public String[] getParameterValues(String name) {
                return READBACK_ITEM.equals(name) && masked != null ? masked.clone() : super.getParameterValues(name);
            }

            @Override public Map<String, String[]> getParameterMap() {
                if (masked == null) return super.getParameterMap();
                var parameters = new LinkedHashMap<>(super.getParameterMap());
                parameters.put(READBACK_ITEM, masked.clone());
                return Collections.unmodifiableMap(parameters);
            }

            @Override public String toString() { return "AttemptViewRequest[redacted]"; }
        }, response);
    }
}

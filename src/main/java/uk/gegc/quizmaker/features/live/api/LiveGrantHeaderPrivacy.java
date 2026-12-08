package uk.gegc.quizmaker.features.live.api;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.util.WebUtils;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Enumeration;

import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.GRANT_HEADER;

@Configuration(proxyBeanMethods = false)
class LiveGrantHeaderPrivacy {
    @Bean
    FilterRegistrationBean<Filter> liveGrantHeaderPrivacyFilter() {
        Filter filter = (request, response, chain) -> {
            if (request instanceof HttpServletRequest http && http.getHeader(GRANT_HEADER) != null) {
                chain.doFilter(new ProtectedGrantRequest(http), response);
            } else {
                chain.doFilter(request, response);
            }
        };
        var registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        registration.setDispatcherTypes(EnumSet.allOf(DispatcherType.class));
        return registration;
    }

    static String grant(HttpServletRequest request) {
        var protectedRequest = WebUtils.getNativeRequest(request, ProtectedGrantRequest.class);
        return protectedRequest == null ? singleGrant(request) : protectedRequest.grant;
    }

    private static String singleGrant(HttpServletRequest request) {
        var headers = request.getHeaders(GRANT_HEADER);
        if (headers == null || !headers.hasMoreElements()) return null;
        String grant = headers.nextElement();
        return headers.hasMoreElements() ? null : grant;
    }

    private static final class ProtectedGrantRequest extends HttpServletRequestWrapper {
        private final String grant;

        private ProtectedGrantRequest(HttpServletRequest request) {
            super(request);
            grant = singleGrant(request);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            // DispatcherServlet formats all enumerated headers when detailed logging is enabled.
            var names = super.getHeaderNames();
            if (names == null) return null;
            return Collections.enumeration(Collections.list(names).stream()
                    .filter(name -> !GRANT_HEADER.equalsIgnoreCase(name)).toList());
        }

        @Override public String getHeader(String name) {
            return GRANT_HEADER.equalsIgnoreCase(name) ? null : super.getHeader(name);
        }

        @Override public Enumeration<String> getHeaders(String name) {
            return GRANT_HEADER.equalsIgnoreCase(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
        }

        @Override public int getIntHeader(String name) {
            return GRANT_HEADER.equalsIgnoreCase(name) ? -1 : super.getIntHeader(name);
        }

        @Override public long getDateHeader(String name) {
            return GRANT_HEADER.equalsIgnoreCase(name) ? -1 : super.getDateHeader(name);
        }
    }
}

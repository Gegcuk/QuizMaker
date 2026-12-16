package uk.gegc.quizmaker.features.recording.api;

import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.Servlet;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;

import java.io.IOException;

/** Only this exact servlet mapping may accept a larger part and multipart envelope. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = RecordingUploadController.ENABLED, havingValue = "true")
class RecordingUploadTransport {
    static final int ENVELOPE_BYTES = 65_536;

    @Bean
    ServletRegistrationBean<HttpServlet> recordingUploadServlet(WebApplicationContext context,
            MultipartProperties multipart, RecordingLimitsProperties limits) {
        var registration = new ServletRegistrationBean<HttpServlet>(
                new UploadServlet(context), RecordingUploadController.PATH);
        registration.setName("recordingUpload");
        registration.setMultipartConfig(new MultipartConfigElement(multipart.getLocation(),
                limits.maxBytes(), limits.maxBytes() + ENVELOPE_BYTES, 0));
        return registration;
    }

    // Keep one root MVC servlet for Spring Security's request matchers. The exact mapping
    // uses the same security filters, MVC context, controllers, advice and converters.
    private static final class UploadServlet extends HttpServlet {
        private final Servlet dispatcher;

        UploadServlet(WebApplicationContext context) {
            dispatcher = new DispatcherServlet(context) {
                @Override protected HttpServletRequest checkMultipart(HttpServletRequest request) {
                    // The handler reads Servlet Parts directly. Keep parser errors inside its
                    // error boundary instead of the generic pre-handler document upload advice.
                    return request;
                }
            };
        }

        @Override public void init() throws ServletException { dispatcher.init(getServletConfig()); }

        @Override protected void service(HttpServletRequest request, HttpServletResponse response)
                throws ServletException, IOException {
            dispatcher.service(request, response);
        }

        @Override public void destroy() { dispatcher.destroy(); }
    }
}

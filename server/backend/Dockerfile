FROM eclipse-temurin:17-jre-alpine

# Install curl for health checks
RUN apk add --no-cache curl

# Create non-root user for security
RUN addgroup -g 1001 -S quizmaker && \
    adduser -S quizmaker -u 1001 -G quizmaker

# Set working directory
WORKDIR /app

# Prepare writable directories without copying the application layer again.
RUN mkdir -p /app/config /app/uploads/documents && \
    chown quizmaker:quizmaker /app /app/config /app/uploads /app/uploads/documents

# The JAR is packaged by the successful CI run and placed in this build context.
COPY --chown=1001:1001 QuizMaker-*.jar app.jar
COPY --chown=1001:1001 application-prod.properties /app/config/application-prod.properties

# Switch to non-root user
USER quizmaker

# Expose port
EXPOSE 8080

# Ongoing container health follows readiness: application, database, and disk only.
HEALTHCHECK --interval=15s --timeout=10s --start-period=6m --retries=4 \
    CMD curl -f http://127.0.0.1:8081/actuator/health/readiness || exit 1

# Run the application
ENTRYPOINT ["java", "-jar", "app.jar", "--spring.config.additional-location=file:/app/config/"]

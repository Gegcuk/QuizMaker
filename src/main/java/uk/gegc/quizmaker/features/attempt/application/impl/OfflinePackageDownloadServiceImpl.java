package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.OfflinePackageDownloadService;
import uk.gegc.quizmaker.features.attempt.application.OfflinePackageService;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;
import uk.gegc.quizmaker.features.attempt.config.OfflinePackageDownloadProperties;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException;
import uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;

import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.DENIED;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.UNAVAILABLE;

@Service
@ConditionalOnProperty(name = OfflinePackageDownloadProperties.ENABLED, havingValue = "true")
@EnableConfigurationProperties(OfflinePackageDownloadProperties.class)
public class OfflinePackageDownloadServiceImpl implements OfflinePackageDownloadService {
    private static final String QUOTA_DIMENSION = "attempt-offline-download";
    private static final String METRIC = "quizmaker.attempt.offline.download";
    private final OfflinePackageService packages;
    private final AuthenticatedSubjectResolver subjects;
    private final AuthRateLimitStore quotas;
    private final MeterRegistry metrics;
    private final Limits limits;
    private final int requestsPerWindow;
    private final Duration window;
    private final SecretKeySpec quotaKey;

    public OfflinePackageDownloadServiceImpl(OfflinePackageService packages, AuthenticatedSubjectResolver subjects,
            AuthRateLimitStore quotas, MeterRegistry metrics, OfflinePackageDownloadProperties properties,
            AuthRateLimitProperties authProperties) {
        this.packages = packages;
        this.subjects = subjects;
        this.quotas = quotas;
        this.metrics = metrics;
        this.limits = new Limits(properties.maxItems(), properties.maxPackageBytes());
        this.requestsPerWindow = properties.requestsPerWindow();
        this.window = Duration.ofSeconds(properties.windowSeconds());
        var sharedKey = new SecretKeySpec(authProperties.getKeySecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        this.quotaKey = new SecretKeySpec(hmac(sharedKey, "quizmaker:attempt-offline-download:v1"), "HmacSHA256");
    }

    @Override
    public OfflinePackageService.Package download(UUID attemptId, UUID packageId) {
        long started = System.nanoTime();
        String outcome = "unavailable";
        try {
            // Resolve identity without touching the target attempt. The independent quota is consumed
            // before package lookup so rejected and successful requests use the same account budget.
            UUID userId = subjects.resolve(attemptId).userId();
            checkQuota(userId);
            var verified = packages.verify(attemptId, packageId, limits);
            OfflineContractException.require(userId.equals(verified.header().subjectId()), DENIED);
            recordBytes(verified.protectedSize());
            outcome = "authorized";
            return verified;
        } catch (RateLimitExceededException failure) {
            outcome = "throttled";
            throw failure;
        } catch (OfflineContractException failure) {
            outcome = switch (failure.reason()) {
                case EXPIRED -> "expired";
                case UNAVAILABLE -> "unavailable";
                default -> "denied";
            };
            throw failure;
        } catch (SubjectResolutionException failure) {
            if (failure.reason() != SubjectResolutionException.Reason.UNAVAILABLE) outcome = "denied";
            throw failure;
        } catch (DatabaseConflictException failure) {
            throw new OfflineContractException(UNAVAILABLE);
        } finally {
            recordOutcome(outcome, started);
        }
    }

    private void checkQuota(UUID userId) {
        String digest = HexFormat.of().formatHex(hmac(quotaKey, userId.toString()));
        var quota = new AuthRateLimitStore.Quota(digest, QUOTA_DIMENSION, requestsPerWindow, window, true);
        long retryAfter;
        try {
            retryAfter = quotas.admit(List.of(quota), true);
        } catch (DataAccessException | TransactionException | IllegalStateException failure) {
            throw new OfflineContractException(UNAVAILABLE);
        }
        if (retryAfter > 0) throw new RateLimitExceededException("Offline download quota exceeded", retryAfter);
    }

    private static byte[] hmac(SecretKeySpec key, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Offline download quota digest unavailable", failure);
        }
    }

    private void recordBytes(int size) {
        try { metrics.summary(METRIC + ".authorized.bytes").record(size); }
        catch (RuntimeException ignored) { /* Telemetry cannot change the download outcome. */ }
    }

    private void recordOutcome(String outcome, long started) {
        try {
            metrics.counter(METRIC, "outcome", outcome).increment();
            Timer.builder(METRIC + ".duration").tag("outcome", outcome).register(metrics)
                    .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) { /* Telemetry cannot change the download outcome. */ }
    }
}

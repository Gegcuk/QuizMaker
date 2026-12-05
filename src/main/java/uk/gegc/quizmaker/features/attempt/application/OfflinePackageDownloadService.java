package uk.gegc.quizmaker.features.attempt.application;

import java.util.UUID;

public interface OfflinePackageDownloadService {
    OfflinePackageService.Package download(UUID attemptId, UUID packageId);
}

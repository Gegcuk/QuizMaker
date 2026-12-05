package uk.gegc.quizmaker.features.attempt.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.ByteArrayInputStream;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.attempt.application.OfflinePackageDownloadService;
import uk.gegc.quizmaker.features.attempt.config.OfflinePackageDownloadProperties;

@RestController
@RequestMapping("/api/v2/attempts")
@Tag(name = "Policy-driven Attempts")
@ConditionalOnProperty(name = OfflinePackageDownloadProperties.ENABLED, havingValue = "true")
public class OfflinePackageDownloadController {
    static final String MANIFEST_VERSION = "QuizMaker-Offline-Manifest-Version";
    static final String ALGORITHM_VERSION = "QuizMaker-Offline-Algorithm-Version";
    static final String KEY_VERSION = "QuizMaker-Offline-Key-Version";
    static final String EXPIRES_AT = "QuizMaker-Offline-Expires-At";
    private static final String PACKAGE_MEDIA_TYPE = "application/vnd.quizmaker.offline-package";
    private static final String PROBLEM_MEDIA_TYPE = "application/problem+json";
    private final OfflinePackageDownloadService downloads;

    public OfflinePackageDownloadController(OfflinePackageDownloadService downloads) {
        this.downloads = downloads;
    }

    @GetMapping(value = "/{attemptId}/offline-packages/{packageId}", produces = PACKAGE_MEDIA_TYPE)
    @Operation(operationId = "downloadOfflinePackage", summary = "Download an issued offline practice package",
            description = "Requires bearer authentication, ATTEMPT_READ, current quiz access, and the matching participant "
                    + "for an eligible active untimed personal practice attempt. Returns the exact stored authenticated "
                    + "encrypted envelope. A retry returns the same complete file while access and the package remain valid. "
                    + "Range is ignored. Unknown, inaccessible, expired, revoked, invalid, and oversized stored packages "
                    + "share one unavailable response. Expiry is exclusive and expressed in UTC. An account-wide quota "
                    + "applies to download requests. The download does not issue a package or grant replay authority. "
                    + "Native clients use the same bearer and binary contract. Keep the file in private app storage "
                    + "and respect the recorded expiry. "
                    + "Disabled by default pending offline conformance and activation.")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "200", description = "Complete encrypted package; the authentication tag is in the envelope",
            content = @Content(mediaType = PACKAGE_MEDIA_TYPE, schema = @Schema(type = "string", format = "binary")),
            headers = {
                @Header(name = HttpHeaders.CONTENT_LENGTH, description = "Encrypted envelope length in bytes",
                        schema = @Schema(type = "integer", format = "int64", minimum = "1", example = "2048")),
                @Header(name = HttpHeaders.CONTENT_DISPOSITION, schema = @Schema(type = "string",
                        example = "attachment; filename=\"quizmaker-offline-package.qmp\"")),
                @Header(name = HttpHeaders.CACHE_CONTROL, schema = @Schema(type = "string", example = "private, no-store")),
                @Header(name = HttpHeaders.ACCEPT_RANGES, schema = @Schema(type = "string", example = "none")),
                @Header(name = MANIFEST_VERSION, schema = @Schema(type = "integer", minimum = "1", example = "1")),
                @Header(name = ALGORITHM_VERSION, schema = @Schema(type = "integer", minimum = "1", example = "1")),
                @Header(name = KEY_VERSION, description = "Recorded key identifier version",
                        schema = @Schema(type = "integer", minimum = "1", example = "1")),
                @Header(name = EXPIRES_AT, schema = @Schema(type = "string", format = "date-time", example = "2026-12-12T12:00:00Z"))
            })
    @ApiResponse(responseCode = "400", description = "Invalid identifier format",
            content = @Content(mediaType = PROBLEM_MEDIA_TYPE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required",
            content = @Content(mediaType = PROBLEM_MEDIA_TYPE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "Package unavailable",
            content = @Content(mediaType = PROBLEM_MEDIA_TYPE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "429", description = "Account download quota exceeded",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Seconds until a retry can be admitted",
                    schema = @Schema(type = "integer", format = "int64", minimum = "1", example = "15")),
            content = @Content(mediaType = PROBLEM_MEDIA_TYPE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "Package verification or download quota temporarily unavailable",
            content = @Content(mediaType = PROBLEM_MEDIA_TYPE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<InputStreamResource> download(@PathVariable UUID attemptId, @PathVariable UUID packageId) {
        var verified = downloads.download(attemptId, packageId);
        var header = verified.header();
        // MVC logs the resource description and excludes this resource type from automatic byte ranges.
        var body = new InputStreamResource(new ByteArrayInputStream(verified.protectedBytes()), "Verified offline package");
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(PACKAGE_MEDIA_TYPE))
                .contentLength(verified.protectedSize())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("quizmaker-offline-package.qmp").build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.ACCEPT_RANGES, "none")
                .header(MANIFEST_VERSION, Integer.toString(header.version()))
                .header(ALGORITHM_VERSION, Integer.toString(header.protection().algorithmVersion()))
                .header(KEY_VERSION, Integer.toString(header.protection().keyVersion()))
                .header(EXPIRES_AT, header.expiresAt().toString())
                .body(body);
    }
}

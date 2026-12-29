package uk.gegc.quizmaker.features.certificate.application;

import java.util.Optional;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.Clarification;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.Correction;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.ReasonCode;

/**
 * The correction source resolves the trusted actor and authorizes the exact committed source fact,
 * certificate and assignment scope through the caller's transaction. It may supply an applicable
 * predefined reason. A clarification additionally requires verified evidence for the original
 * revocation. Missing or ambiguous source adapters deny access, including on replay.
 */
public interface CertificateCorrectionAuthority {
    record AuthorizedCorrection(ReasonCode reason) { }

    Optional<AuthorizedCorrection> authorize(Correction command);
    Optional<ReasonCode> authorize(Clarification command);
}

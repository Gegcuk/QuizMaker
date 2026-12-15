package uk.gegc.quizmaker.features.quiz.application.query.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.Nullable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizGenerationStatus;
import uk.gegc.quizmaker.features.quiz.application.query.LinkFetchStateReader;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgress;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgressService;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.UnauthorizedException;

import java.util.UUID;
import java.util.function.Supplier;

@Service
@Slf4j
public class SourceProgressServiceImpl implements SourceProgressService {
    private final RecordingStatusService recordings;
    private final LinkFetchStateReader fetches;
    private final AuthenticatedUserLookup users;

    public SourceProgressServiceImpl(@Nullable RecordingStatusService recordings,
                                     @Nullable LinkFetchStateReader fetches, AuthenticatedUserLookup users) {
        this.recordings = recordings;
        this.fetches = fetches;
        this.users = users;
    }

    @Override
    public SourceProgress.Recording recording(UUID recordingId) {
        return project(() -> {
            if (recordingId == null) throw new ReadFailure(Failure.INVALID_ID);
            if (recordings == null) throw new ReadFailure(Failure.UNAVAILABLE);
            // The recording query owns the transaction, current grants, evidence validation and clock.
            var status = recordings.read(recordingId);
            if (!recordingId.equals(status.recordingId())) throw new ReadFailure(Failure.UNAVAILABLE);
            return new SourceProgress.Recording(status);
        });
    }

    @Override
    public SourceProgress.Fetch fetch(UUID fetchId) {
        return project(() -> {
            if (fetchId == null) throw new ReadFailure(Failure.INVALID_ID);
            if (fetches == null) throw new ReadFailure(Failure.UNAVAILABLE);
            UUID actor = currentActor();
            var snapshot = fetches.read(actor, fetchId).orElseThrow(() -> new ReadFailure(Failure.NOT_FOUND));
            if (!actor.equals(snapshot.ownerId()) || !fetchId.equals(snapshot.fetchId())
                    || snapshot.sourceScope() == null || !snapshot.sourceScope().equals(snapshot.currentScope())) {
                throw new ReadFailure(Failure.NOT_FOUND);
            }
            if (snapshot.schemaVersion() != 1 || snapshot.sourceRevisionId() == null
                    || !snapshot.sourceRevisionId().equals(snapshot.stageRevisionId())) {
                throw new ReadFailure(Failure.UNAVAILABLE);
            }
            return new SourceProgress.Fetch(fetchId, snapshot.sourceRevisionId(), snapshot.stageVersion(), snapshot.state());
        });
    }

    private UUID currentActor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof UsernamePasswordAuthenticationToken) || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserDetails principal)
                || !principal.isEnabled() || !principal.isAccountNonLocked() || !principal.isAccountNonExpired()
                || !principal.isCredentialsNonExpired() || principal.getUsername() == null
                || !principal.getUsername().equals(authentication.getName())) {
            throw new ReadFailure(Failure.UNAUTHENTICATED);
        }
        return users.findActiveUserId(principal.getUsername()).orElseThrow(() -> new ReadFailure(Failure.FORBIDDEN));
    }

    @Override
    public SourceProgress.Generation generation(QuizGenerationStatus authorizedJob) {
        return project(() -> {
            UUID jobId = UUID.fromString(authorizedJob.jobId());
            if (!jobId.toString().equalsIgnoreCase(authorizedJob.jobId())) throw new ReadFailure(Failure.UNAVAILABLE);
            return new SourceProgress.Generation(jobId, authorizedJob.status(), authorizedJob.progressPercentage());
        });
    }

    private <T extends SourceProgress> T project(Supplier<T> read) {
        Failure reason;
        try {
            var result = read.get();
            log.debug("Source progress step={} activity={}", result.step(), result.activity());
            return result;
        } catch (ReadFailure failure) {
            reason = failure.reason();
        } catch (RecordingStatusService.ReadFailure failure) {
            reason = switch (failure.reason()) {
                case INVALID_ID -> Failure.INVALID_ID;
                case UNAUTHENTICATED -> Failure.UNAUTHENTICATED;
                case FORBIDDEN -> Failure.FORBIDDEN;
                case NOT_FOUND -> Failure.NOT_FOUND;
                case UNAVAILABLE -> Failure.UNAVAILABLE;
            };
        } catch (UnauthorizedException | AuthenticationCredentialsNotFoundException denied) {
            reason = Failure.UNAUTHENTICATED;
        } catch (ForbiddenException | AccessDeniedException denied) {
            reason = Failure.FORBIDDEN;
        } catch (RuntimeException unavailable) {
            reason = Failure.UNAVAILABLE;
        }
        // Even a typed reader failure can carry sensitive causes or suppressed exceptions.
        log.debug("Source progress read failure={}", reason);
        throw new ReadFailure(reason);
    }
}

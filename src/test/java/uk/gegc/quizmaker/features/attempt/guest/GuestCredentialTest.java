package uk.gegc.quizmaker.features.attempt.guest;

import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport.Presentation;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential;

import static org.assertj.core.api.Assertions.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential.Kind.*;

class GuestCredentialTest {
    @Test void usesCanonicalOpaqueValuesWithSeparateEntryAndAccessKinds() {
        var entry = GuestCredential.generate(ENTRY);
        var access = GuestCredential.generate(ACCESS);
        var value = access.valueForTransport();
        var digest = access.fingerprint(ACCESS);
        assertThat(GuestCredential.parse(ACCESS, value).fingerprint(ACCESS).matches(digest)).isTrue();
        assertThat(GuestCredential.generate(ACCESS).fingerprint(ACCESS).matches(digest)).isFalse();
        assertThatThrownBy(() -> GuestCredential.parse(ACCESS, entry.valueForTransport())).isInstanceOf(GuestAccessException.class);
        assertThatThrownBy(() -> GuestCredential.parse(ACCESS, digest.hex())).isInstanceOf(GuestAccessException.class);
        assertThatThrownBy(() -> GuestCredential.parse(ACCESS, value + "=")).isInstanceOf(GuestAccessException.class);
        assertThatThrownBy(() -> GuestCredential.parse(ACCESS, value.substring(0, 46) + "B"))
                .isInstanceOf(GuestAccessException.class);
        assertThat(access.toString()).doesNotContain(value);
        assertThat(digest.toString()).doesNotContain(digest.hex());
    }

    @Test void acceptsOneDedicatedTransportAndRejectsAmbiguousAndSignedInContexts() {
        var access = GuestCredential.generate(ACCESS);
        var value = access.valueForTransport();
        var web = new Presentation(value, null, false);
        var nativeApp = new Presentation(null, value, false);
        assertThat(web.access().fingerprint(ACCESS).matches(nativeApp.access().fingerprint(ACCESS))).isTrue();
        assertThat(web.toString()).doesNotContain(value);
        assertThatThrownBy(() -> new Presentation(value, value, false).access()).hasMessage("DENIED");
        assertThatThrownBy(() -> new Presentation(value, null, true).access()).hasMessage("DENIED");
        assertThatThrownBy(() -> new Presentation(null, null, false).access()).hasMessage("DENIED");
    }
}

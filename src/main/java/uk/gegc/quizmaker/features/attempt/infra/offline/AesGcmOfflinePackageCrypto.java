package uk.gegc.quizmaker.features.attempt.infra.offline;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Header;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Manifest;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Protection;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageCrypto;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageKeys;

import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.require;

@Component
public final class AesGcmOfflinePackageCrypto implements OfflinePackageCrypto {
    private static final int ALGORITHM_VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final int ENVELOPE_OVERHEAD = NONCE_BYTES + TAG_BYTES;
    private static final byte[] PURPOSE = "quizmaker.offline.issuance.v1".getBytes(StandardCharsets.US_ASCII);

    private final ObjectProvider<OfflinePackageKeys> keys;
    private final SecureRandom random = new SecureRandom();

    public AesGcmOfflinePackageCrypto(ObjectProvider<OfflinePackageKeys> keys) {
        this.keys = keys;
    }

    @Override public Sealer active() {
        var key = keyring().active().orElseThrow(() -> new OfflineContractException(UNAVAILABLE));
        require(key.version() > 0 && key.key() != null, UNAVAILABLE);
        var protection = new Protection(ALGORITHM_VERSION, key.version());
        return new Sealer() {
            @Override public Protection protection() { return protection; }

            @Override public byte[] seal(Manifest manifest, UUID commandId, Limits limits) {
                require(protection.equals(manifest.header().protection()), UNSUPPORTED_VERSION);
                require(limits.maxPackageBytes() > ENVELOPE_OVERHEAD, LIMIT);
                var nonce = new byte[NONCE_BYTES];
                random.nextBytes(nonce);
                try {
                    var cipher = cipher(Cipher.ENCRYPT_MODE, key.key(), nonce, manifest.header(), commandId);
                    var output = new ByteArrayOutputStream();
                    output.writeBytes(nonce);
                    var sink = new OutputStream() {
                        @Override public void write(int value) {
                            write(new byte[]{(byte) value}, 0, 1);
                        }

                        @Override public void write(byte[] bytes, int offset, int length) {
                            byte[] encrypted = cipher.update(bytes, offset, length);
                            if (encrypted != null) output.writeBytes(encrypted);
                        }
                    };
                    var plaintextLimits = new Limits(limits.maxItems(), limits.maxPackageBytes() - ENVELOPE_OVERHEAD);
                    OfflineManifestJson.write(manifest, plaintextLimits, sink);
                    output.writeBytes(cipher.doFinal());
                    limits.requirePackageBytes(output.size());
                    return output.toByteArray();
                } catch (GeneralSecurityException failure) {
                    throw new OfflineContractException(UNAVAILABLE);
                }
            }
        };
    }

    @Override public int authenticate(Header header, UUID commandId, byte[] protectedBytes) {
        require(header.protection().algorithmVersion() == ALGORITHM_VERSION, UNSUPPORTED_VERSION);
        require(protectedBytes.length > ENVELOPE_OVERHEAD, DENIED);
        var key = keyring().readable(header.protection().keyVersion())
                .orElseThrow(() -> new OfflineContractException(UNAVAILABLE));
        var nonce = Arrays.copyOf(protectedBytes, NONCE_BYTES);
        try {
            var cipher = cipher(Cipher.DECRYPT_MODE, key, nonce, header, commandId);
            byte[] plaintext = cipher.doFinal(protectedBytes, NONCE_BYTES, protectedBytes.length - NONCE_BYTES);
            try { return OfflineManifestJson.authenticatedItemCount(plaintext); }
            finally { Arrays.fill(plaintext, (byte) 0); }
        } catch (AEADBadTagException badTag) {
            throw new OfflineContractException(DENIED);
        } catch (GeneralSecurityException failure) {
            throw new OfflineContractException(UNAVAILABLE);
        }
    }

    private OfflinePackageKeys keyring() {
        var keyring = keys.getIfUnique();
        if (keyring == null) throw new OfflineContractException(UNAVAILABLE);
        return keyring;
    }

    private static Cipher cipher(int mode, SecretKey key, byte[] nonce, Header header, UUID commandId)
            throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * Byte.SIZE, nonce));
        cipher.updateAAD(PURPOSE);
        var binding = ByteBuffer.allocate(4 * Integer.BYTES + 5 * 2 * Long.BYTES + Long.BYTES
                + 2 * (Long.BYTES + Integer.BYTES));
        binding.putInt(header.version()).putInt(header.formSchemaVersion())
                .putInt(header.protection().algorithmVersion()).putInt(header.protection().keyVersion());
        put(binding, header.packageId());
        put(binding, header.subjectId());
        put(binding, header.attemptId());
        put(binding, header.formId());
        put(binding, commandId);
        binding.putLong(header.issuedStateVersion());
        put(binding, header.issuedAt());
        put(binding, header.expiresAt());
        cipher.updateAAD(binding.array());
        return cipher;
    }

    private static void put(ByteBuffer binding, UUID value) {
        binding.putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits());
    }

    private static void put(ByteBuffer binding, Instant value) {
        binding.putLong(value.getEpochSecond()).putInt(value.getNano());
    }
}

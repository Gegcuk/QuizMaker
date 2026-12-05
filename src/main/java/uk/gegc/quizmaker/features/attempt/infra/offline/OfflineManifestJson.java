package uk.gegc.quizmaker.features.attempt.infra.offline;

import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.io.OutputStream;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Manifest;

import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.INVALID;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.LIMIT;

/** Counts the exact compact UTF-8 manifest without holding a plaintext byte array. */
public final class OfflineManifestJson {
    private static final ObjectWriter WRITER = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .build()
            .writerFor(Manifest.class);

    private OfflineManifestJson() { }

    /**
     * Write only to a provisional sink that issuance can discard on any failure. The destination
     * remains caller-owned. Apply the byte cap again to the finished encrypted package.
     */
    public static long write(Manifest manifest, Limits limits, OutputStream destination) {
        if (manifest == null || limits == null || destination == null) throw new OfflineContractException(INVALID);
        if (manifest.form().items().size() > limits.maxItems()) throw new OfflineContractException(LIMIT);
        var output = new BoundedOutput(limits.maxPackageBytes(), destination);
        try {
            WRITER.writeValue(output, manifest);
        } catch (IOException e) {
            // An over-limit write may be wrapped by Jackson, and neither exception exposes content.
            throw new OfflineContractException(output.exceeded ? LIMIT : INVALID);
        }
        return output.written;
    }

    private static final class BoundedOutput extends OutputStream {
        private final long limit;
        private final OutputStream output;
        private long written;
        private boolean exceeded;

        BoundedOutput(long limit, OutputStream output) {
            this.limit = limit;
            this.output = output;
        }

        @Override
        public void write(int value) throws IOException {
            reserve(1);
            output.write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            reserve(length);
            output.write(bytes, offset, length);
        }

        private void reserve(int length) throws IOException {
            if (length > limit - written) {
                exceeded = true;
                throw new IOException("Manifest size limit exceeded");
            }
            written += length;
        }
    }
}

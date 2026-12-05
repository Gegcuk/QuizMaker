package uk.gegc.quizmaker.features.attempt.infra.offline;

import com.fasterxml.jackson.core.JsonParser;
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

import static com.fasterxml.jackson.core.JsonToken.*;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.DENIED;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.INVALID;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.LIMIT;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.require;

/** Writes and inspects the bounded v1 manifest without constructing intermediate JSON trees. */
public final class OfflineManifestJson {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .build();
    private static final ObjectWriter WRITER = MAPPER.writerFor(Manifest.class);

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

    /** Read only after AEAD verification. Count the actual form items rather than a second count field. */
    static int authenticatedItemCount(byte[] plaintext) {
        try (var parser = MAPPER.createParser(plaintext)) {
            require(parser.nextToken() == START_OBJECT, DENIED);
            int count = -1;
            while (parser.nextToken() == FIELD_NAME) {
                String name = parser.currentName();
                parser.nextToken();
                if ("form".equals(name)) {
                    require(count == -1 && parser.currentToken() == START_OBJECT, DENIED);
                    count = countFormItems(parser);
                } else {
                    parser.skipChildren();
                }
            }
            require(parser.currentToken() == END_OBJECT && parser.nextToken() == null && count > 0, DENIED);
            return count;
        } catch (IOException failure) {
            throw new OfflineContractException(DENIED);
        }
    }

    private static int countFormItems(JsonParser parser) throws IOException {
        int count = -1;
        while (parser.nextToken() == FIELD_NAME) {
            String name = parser.currentName();
            parser.nextToken();
            if ("items".equals(name)) {
                require(count == -1 && parser.currentToken() == START_ARRAY, DENIED);
                count = 0;
                while (parser.nextToken() == START_OBJECT) {
                    parser.skipChildren();
                    count++;
                }
                require(parser.currentToken() == END_ARRAY, DENIED);
            } else {
                parser.skipChildren();
            }
        }
        require(parser.currentToken() == END_OBJECT && count > 0, DENIED);
        return count;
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

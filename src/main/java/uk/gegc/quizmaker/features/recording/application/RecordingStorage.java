package uk.gegc.quizmaker.features.recording.application;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Optional;
import java.util.UUID;

/** Private, immutable objects addressed only by a server-generated revision.
 * An exclusive, nonblocking guard spans all instances. Empty means busy. Acquiring the
 * guard creates no content. Process loss releases it and fences any outstanding writer.
 * No storage operation may run in a database transaction.
 */
public interface RecordingStorage {
    Optional<Guard> tryAcquire(UUID revisionId) throws IOException;

    interface Guard extends AutoCloseable {
        /** Create once. Successful close means the entire object is durable. */
        OutputStream create() throws IOException;

        /** Open only this durable, immutable revision. */
        InputStream open() throws IOException;

        /** Delete this generation including any partial upload. Missing is success. */
        void delete() throws IOException;

        @Override void close() throws IOException;
    }
}

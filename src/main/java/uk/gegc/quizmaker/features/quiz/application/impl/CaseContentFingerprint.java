package uk.gegc.quizmaker.features.quiz.application.impl;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Command;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Direct;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Document;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class CaseContentFingerprint {
    private CaseContentFingerprint() { }

    /** Fingerprints bounded command inputs, never reads or hashes the selected source document. */
    static byte[] sources(Command command) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                out.writeInt(CaseContent.VERSION);
                out.writeInt(command.revision().caseBlocks().size());
                for (var block : command.revision().caseBlocks()) {
                    out.writeUTF(block.id().toString());
                    var source = command.sourcesByCaseId().get(block.id());
                    out.writeUTF(source.kind().name());
                    if (source instanceof Direct direct) {
                        var bytes = direct.text().getBytes(StandardCharsets.UTF_8);
                        out.writeInt(bytes.length);
                        out.write(bytes);
                    } else if (source instanceof Document document) {
                        out.writeUTF(document.documentId().toString());
                        out.writeLong(document.sourceVersion());
                        out.writeInt(document.ranges().size());
                        for (var range : document.ranges()) {
                            out.writeInt(range.start());
                            out.writeInt(range.end());
                        }
                    }
                }
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException | IOException failure) {
            throw new IllegalStateException("Case content fingerprint unavailable", failure);
        }
    }
}

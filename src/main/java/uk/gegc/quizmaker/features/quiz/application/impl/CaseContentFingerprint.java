package uk.gegc.quizmaker.features.quiz.application.impl;

import uk.gegc.quizmaker.features.quiz.application.QuizSectionAuthoring.Publication;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Command;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Direct;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Document;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Source;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.UUID;

final class CaseContentFingerprint {
    private CaseContentFingerprint() { }

    /** Fingerprints bounded command inputs, never reads or hashes the selected source document. */
    static byte[] sources(Command command) {
        return fingerprint(out -> {
            out.writeInt(CaseContent.VERSION);
            out.writeInt(command.revision().caseBlocks().size());
            for (var block : command.revision().caseBlocks()) {
                out.writeUTF(block.id().toString());
                writeSource(out, command.sourcesByCaseId().get(block.id()));
            }
        });
    }

    static byte[] authorRequest(Publication command) {
        return fingerprint(out -> {
            // Separate this public request from the internal source-only fingerprint.
            out.writeInt(-1);
            out.writeUTF(command.quizId().toString());
            out.writeUTF(command.revisionId().toString());
            out.writeUTF(command.baseRevisionId().toString());
            out.writeInt(command.sections().size());
            for (var section : command.sections()) {
                out.writeUTF(section.title());
                out.writeBoolean(section.instructions() != null);
                if (section.instructions() != null) out.writeUTF(section.instructions());
                writeIds(out, section.questionRevisionIds());
                out.writeInt(section.cases().size());
                for (var block : section.cases()) {
                    writeIds(out, block.questionRevisionIds());
                    out.writeBoolean(block.atomic());
                    writeSource(out, block.source());
                }
            }
        });
    }

    private static void writeIds(DataOutputStream out, List<UUID> ids) throws IOException {
        out.writeInt(ids.size());
        for (var id : ids) out.writeUTF(id.toString());
    }

    private static void writeSource(DataOutputStream out, Source source) throws IOException {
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

    private static byte[] fingerprint(Encoding encoding) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                encoding.write(out);
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException | IOException failure) {
            throw new IllegalStateException("Case content fingerprint unavailable", failure);
        }
    }

    @FunctionalInterface
    private interface Encoding {
        void write(DataOutputStream out) throws IOException;
    }
}

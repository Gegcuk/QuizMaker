package uk.gegc.quizmaker.features.quiz.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.BinarySchema;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;

import java.util.List;

/** The controller receives file bytes separately from the validated settings DTO. */
public final class GenerationUploadOpenApiCustomizer implements GlobalOpenApiCustomizer {
    @Override
    public void customise(OpenAPI api) {
        if (api.getPaths() == null) return;
        var path = api.getPaths().get("/api/v1/quizzes/generate-from-upload");
        if (path == null || path.getPost() == null) return;

        var form = api.getComponents().getSchemas().get("GenerateQuizFromUploadRequest");
        form.addProperty("file", new BinarySchema().description("PDF, EPUB or UTF-8 text document with a filename."));
        form.setRequired(List.of("file", "questionsPerType", "difficulty"));

        // Spring accepts these request parameters as form fields. Do not require a second copy in the URL.
        var parameters = path.getPost().getParameters();
        if (parameters != null) {
            parameters.stream().filter(parameter -> "query".equals(parameter.getIn())
                            && form.getRequired().contains(parameter.getName()))
                    .forEach(parameter -> parameter.setRequired(false));
        }
    }
}

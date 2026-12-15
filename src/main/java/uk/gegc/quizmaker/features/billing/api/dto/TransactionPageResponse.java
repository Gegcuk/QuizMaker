package uk.gegc.quizmaker.features.billing.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** Documents the existing Spring Data response without changing its serialization. */
@Schema(description = "The authenticated account's token history, newest first")
public record TransactionPageResponse(
        List<TransactionDto> content, int totalPages, long totalElements, int size, int number,
        TransactionSort sort, boolean first, boolean last, int numberOfElements, boolean empty,
        TransactionPageable pageable) {

    public record TransactionSort(boolean sorted, boolean unsorted, boolean empty) { }

    public record TransactionPageable(int pageNumber, int pageSize, long offset, TransactionSort sort,
                                      boolean paged, boolean unpaged) { }
}

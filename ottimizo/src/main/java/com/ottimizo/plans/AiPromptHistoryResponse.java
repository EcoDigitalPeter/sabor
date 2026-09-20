package com.ottimizo.plans;

import java.time.OffsetDateTime;

public record AiPromptHistoryResponse(
    String content,
    String instruction,
    OffsetDateTime createdAt
) {
    public static AiPromptHistoryResponse from(AiPromptHistory history) {
        return new AiPromptHistoryResponse(history.content(), history.instruction(), history.createdAt());
    }
}

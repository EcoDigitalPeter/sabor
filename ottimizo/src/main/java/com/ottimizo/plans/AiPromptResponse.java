package com.ottimizo.plans;

import java.time.OffsetDateTime;
import java.util.List;

public record AiPromptResponse(
    String promptKey,
    String content,
    OffsetDateTime updatedAt,
    List<AiPromptHistoryResponse> history
) {
    public static AiPromptResponse from(AiPrompt prompt) {
        return new AiPromptResponse(prompt.promptKey(), prompt.content(), prompt.updatedAt(), null);
    }

    public static AiPromptResponse withHistory(AiPrompt prompt, List<AiPromptHistory> history) {
        return new AiPromptResponse(
            prompt.promptKey(),
            prompt.content(),
            prompt.updatedAt(),
            history.stream().map(AiPromptHistoryResponse::from).toList()
        );
    }
}

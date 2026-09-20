package com.ottimizo.plans;

public record AiPromptDraftResponse(
    String promptKey,
    String currentContent,
    String draftContent
) {
}

package com.ottimizo.plans;

import jakarta.validation.constraints.NotBlank;

public record AiPromptDraftRequest(@NotBlank String instruction) {
}

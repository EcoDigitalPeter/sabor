package com.ottimizo.plans;

import jakarta.validation.constraints.NotBlank;

public record AiPromptApproveRequest(
    @NotBlank String content,
    String instruction
) {
}

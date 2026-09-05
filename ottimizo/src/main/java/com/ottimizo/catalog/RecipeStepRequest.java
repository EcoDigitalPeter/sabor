package com.ottimizo.catalog;

import jakarta.validation.constraints.NotBlank;

public record RecipeStepRequest(
    @NotBlank(message = "Indique o texto do passo.") String text
) {
}

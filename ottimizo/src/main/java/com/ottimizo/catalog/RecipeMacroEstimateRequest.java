package com.ottimizo.catalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record RecipeMacroEstimateRequest(
    @NotEmpty(message = "Adicione pelo menos um ingrediente.") @Valid List<RecipeIngredientRequest> ingredients
) {
}

package com.ottimizo.catalog;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

public record RecipeIngredientRequest(
    @NotNull(message = "Indique o ingrediente.") Long ingredientId,
    @NotNull(message = "Indique a quantidade.") @Positive(message = "A quantidade deve ser superior a 0.") BigDecimal quantity,
    @NotBlank(message = "Indique a unidade do ingrediente.") String unit
) {
}

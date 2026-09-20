package com.ottimizo.plans;

import com.fasterxml.jackson.databind.JsonNode;
import com.ottimizo.catalog.RecipeSnapshotFactory;

/**
 * Resposta de {@code POST}/{@code GET .../me/recipes/adhoc} — forma alinhada
 * com {@code components.schemas.AdHocRecipeHandle} em api.d.ts. {@code recipe}
 * so vem preenchido quando {@code status == READY}, ja escalado por
 * {@code householdSize} (ver {@link RecipeSnapshotFactory#scaleIngredients}).
 */
public record AdHocRecipeHandle(
    Long id,
    MealGenerationStatus status,
    JsonNode recipe
) {

    public static AdHocRecipeHandle from(AdHocRecipeRequest request, int householdSize) {
        return new AdHocRecipeHandle(
            request.id(),
            request.status(),
            RecipeSnapshotFactory.scaleIngredients(request.recipeSnapshot(), householdSize)
        );
    }
}

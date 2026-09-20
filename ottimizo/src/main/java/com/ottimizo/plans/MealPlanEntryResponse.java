package com.ottimizo.plans;

import com.fasterxml.jackson.databind.JsonNode;
import com.ottimizo.catalog.RecipeSnapshotFactory;

/**
 * Forma alinhada com {@code MealPlanEntry} em
 * levesabor-web/src/types/api.d.ts. {@code recipe} e o
 * {@code recipe_snapshot} (jsonb) gravado no momento da geracao (BE-C03) ja
 * na forma de {@code RecipeSnapshot} (recipeId, name, kcal, prepMinutes,
 * estimatedCostMt, macros, healthTags, healthNote, ingredients, steps) --
 * so' e' escalado por {@code householdSize} aqui, na resposta (ver
 * {@link RecipeSnapshotFactory#scaleIngredients}), nunca no momento em que
 * e' gravado.
 */
public record MealPlanEntryResponse(
    Long id,
    MealSlot mealSlot,
    JsonNode recipe,
    EntryFeedback feedback,
    boolean completed
) {

    public static MealPlanEntryResponse from(MealPlanEntry entry, int householdSize) {
        return new MealPlanEntryResponse(
            entry.id(),
            entry.mealSlot(),
            RecipeSnapshotFactory.scaleIngredients(entry.recipeSnapshot(), householdSize),
            entry.feedback(),
            entry.completed()
        );
    }
}

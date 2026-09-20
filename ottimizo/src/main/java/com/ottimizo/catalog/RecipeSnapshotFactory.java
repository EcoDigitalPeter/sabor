package com.ottimizo.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import org.springframework.stereotype.Component;

/**
 * Constroi o {@code RecipeSnapshot} (forma alinhada com
 * {@code components.schemas.RecipeSnapshot} em
 * {@code levesabor-web/src/types/api.d.ts}: {@code recipeId}, {@code name},
 * {@code kcal}, {@code prepMinutes}, {@code estimatedCostMt}, {@code macros}
 * ({@code proteina}/{@code carbs}/{@code gordura}/{@code fibra}),
 * {@code healthTags}, {@code healthNote}, {@code ingredients}, {@code steps})
 * a partir de um {@link Recipe} vivo do catalogo. Usado por
 * {@code MealPlanSwapService} (BE-C05) para gravar o novo
 * {@code recipe_snapshot} no momento da troca; a geracao inicial do plano
 * (BE-C03) ainda nao existe nesta branch, mas quando for construida deve
 * poder reutilizar esta mesma fabrica em vez de duplicar o mapeamento.
 */
@Component
public class RecipeSnapshotFactory {

    private final ObjectMapper objectMapper;

    public RecipeSnapshotFactory(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public ObjectNode from(Recipe recipe) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("recipeId", recipe.id());
        node.put("name", recipe.name());
        if (recipe.imageUrl() != null) {
            node.put("imageUrl", recipe.imageUrl());
        }
        if (recipe.kcal() != null) {
            node.put("kcal", recipe.kcal());
        }
        node.put("prepMinutes", recipe.prepMinutes());
        if (recipe.estimatedCostMt() != null) {
            node.put("estimatedCostMt", recipe.estimatedCostMt());
        }

        ObjectNode macros = node.putObject("macros");
        macros.put("proteina", recipe.proteinPct());
        macros.put("carbs", recipe.carbsPct());
        macros.put("gordura", recipe.fatPct());
        macros.put("fibra", recipe.fiberPct());

        ArrayNode healthTags = node.putArray("healthTags");
        recipe.healthTags().forEach(healthTags::add);

        if (recipe.healthNote() != null) {
            node.put("healthNote", recipe.healthNote());
        }

        ArrayNode ingredients = node.putArray("ingredients");
        recipe.ingredients().forEach(line -> {
            ObjectNode ingredientNode = ingredients.addObject();
            if (line.ingredient() != null) {
                ingredientNode.put("ingredientId", line.ingredient().id());
            }
            ingredientNode.put("name", line.nameSnapshot());
            ingredientNode.put("quantity", line.quantity());
            ingredientNode.put("unit", line.unit());
        });

        ArrayNode steps = node.putArray("steps");
        recipe.steps().forEach(step -> {
            ObjectNode stepNode = steps.addObject();
            stepNode.put("order", step.stepOrder());
            stepNode.put("text", step.text());
        });

        return node;
    }

    /**
     * Escala {@code ingredients[].quantity} e {@code estimatedCostMt} de um
     * {@code RecipeSnapshot} ja construido por {@code householdSize} (F1-CLI
     * "pessoas em casa", {@code ClientProfile.householdSize}) -- {@code kcal}
     * e {@code macros} ficam sempre inalterados, pois representam a nutricao
     * da pessoa do perfil, nao da casa toda. Nunca escala no momento em que o
     * snapshot e gravado ({@link #from(Recipe)}) -- so' na resposta ao
     * cliente, para {@code Recipe}/{@code RecipeIngredient} (catalogo
     * partilhado entre utilizadores) e o proprio {@code recipe_snapshot}
     * gravado continuarem sempre a representar 1 pessoa.
     */
    public static JsonNode scaleIngredients(JsonNode snapshot, int householdSize) {
        if (snapshot == null || householdSize <= 1) {
            return snapshot;
        }
        BigDecimal factor = BigDecimal.valueOf(householdSize);
        ObjectNode copy = snapshot.deepCopy();

        JsonNode estimatedCostMt = copy.path("estimatedCostMt");
        if (estimatedCostMt.isNumber()) {
            copy.put("estimatedCostMt", estimatedCostMt.decimalValue().multiply(factor));
        }

        JsonNode ingredients = copy.path("ingredients");
        if (ingredients.isArray()) {
            for (JsonNode ingredientNode : ingredients) {
                if (ingredientNode instanceof ObjectNode ingredientObject) {
                    JsonNode quantity = ingredientObject.path("quantity");
                    if (quantity.isNumber()) {
                        ingredientObject.put("quantity", quantity.decimalValue().multiply(factor));
                    }
                }
            }
        }

        return copy;
    }
}

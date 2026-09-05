package com.ottimizo.catalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.List;

/**
 * Payload de criacao/edicao de receita. {@code ingredients} e {@code steps}
 * substituem sempre a lista completa (padrao PUT). Quando
 * {@code macrosOverride = true}, {@code kcal}/{@code proteinPct}/
 * {@code carbsPct}/{@code fatPct}/{@code fiberPct} sao usados tal como
 * enviados; quando {@code false} (ou omisso), esses campos sao ignorados e
 * recalculados por {@link RecipeMacroCalculator} a partir de {@code ingredients}.
 */
public record RecipeRequest(
    @NotBlank(message = "Indique o nome da receita.") String name,
    String description,
    String mealTag,
    String healthNote,
    @NotNull(message = "Indique os minutos de preparação.") @Min(value = 0, message = "Os minutos de preparação não podem ser negativos.") Integer prepMinutes,
    @NotNull(message = "Indique o número de doses.") @Min(value = 1, message = "O número de doses deve ser pelo menos 1.") @Max(value = 12, message = "O número de doses não pode ser superior a 12.") Integer servings,
    @Positive(message = "O custo estimado deve ser superior a 0.") BigDecimal estimatedCostMt,
    @NotNull(message = "Indique as etiquetas de saúde.") List<@NotBlank(message = "Etiqueta de saúde inválida.") String> healthTags,
    @NotNull(message = "Adicione pelo menos um ingrediente.") @Valid List<RecipeIngredientRequest> ingredients,
    @NotNull(message = "Adicione pelo menos um passo.") @Valid List<RecipeStepRequest> steps,
    boolean macrosOverride,
    @DecimalMin(value = "0", message = "As calorias não podem ser negativas.") @DecimalMax(value = "900", message = "As calorias excedem o limite permitido.") BigDecimal kcal,
    @Min(value = 0, message = "A percentagem de proteína deve estar entre 0 e 100.") @Max(value = 100, message = "A percentagem de proteína deve estar entre 0 e 100.") Integer proteinPct,
    @Min(value = 0, message = "A percentagem de hidratos deve estar entre 0 e 100.") @Max(value = 100, message = "A percentagem de hidratos deve estar entre 0 e 100.") Integer carbsPct,
    @Min(value = 0, message = "A percentagem de gordura deve estar entre 0 e 100.") @Max(value = 100, message = "A percentagem de gordura deve estar entre 0 e 100.") Integer fatPct,
    @Min(value = 0, message = "A percentagem de fibra deve estar entre 0 e 100.") @Max(value = 100, message = "A percentagem de fibra deve estar entre 0 e 100.") Integer fiberPct
) {
}

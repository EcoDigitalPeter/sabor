package com.ottimizo.catalog;

import com.ottimizo.catalog.NutritionEstimatorService.IngredientRef;
import com.ottimizo.catalog.RecipeMacroCalculator.Breakdown;
import com.ottimizo.catalog.RecipeMacroCalculator.LineBreakdown;
import com.ottimizo.catalog.RecipeMacroCalculator.Origin;
import com.ottimizo.common.error.ErrorCode;
import com.ottimizo.common.error.ServiceException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Estimativa de calorias para o ecra de admin ("Estimar com IA") e relatorio
 * de recalculo das receitas existentes. A IA so' resolve pesos por unidade e
 * sugere kcal/100 g em falta ({@link NutritionEstimatorService}); o total e'
 * sempre calculado por {@link RecipeMacroCalculator} com dados curados.
 */
@Service
public class RecipeMacroEstimateService {

    private static final BigDecimal MIN_PLAUSIBLE_KCAL = BigDecimal.valueOf(50);
    private static final BigDecimal MAX_PLAUSIBLE_KCAL = BigDecimal.valueOf(1500);

    public record Line(
        Long ingredientId,
        String ingredientName,
        BigDecimal quantity,
        String unit,
        BigDecimal kcalPer100g,
        BigDecimal gramsUsed,
        BigDecimal kcal,
        Origin origin,
        String warning
    ) {
        static Line from(LineBreakdown line) {
            return new Line(
                line.ingredientId(), line.ingredientName(), line.quantity(), line.unit(),
                line.kcalPer100g(), line.gramsUsed(), line.kcal(), line.origin(), line.warning()
            );
        }
    }

    public record KcalSuggestion(Long ingredientId, String ingredientName, BigDecimal kcalPer100g) {
    }

    public record Estimate(
        BigDecimal kcal,
        Integer proteinPct,
        Integer carbsPct,
        Integer fatPct,
        Integer fiberPct,
        List<Line> lines,
        List<String> warnings,
        List<KcalSuggestion> kcalSuggestions
    ) {
    }

    public record RecalculationRow(
        Long recipeId,
        String name,
        BigDecimal currentKcal,
        BigDecimal newKcal,
        List<String> warnings,
        boolean applied
    ) {
    }

    private final IngredientRepository ingredients;
    private final RecipeRepository recipes;
    private final RecipeMacroCalculator calculator;
    private final UnitWeightService unitWeights;
    private final NutritionEstimatorService estimator;

    public RecipeMacroEstimateService(
        IngredientRepository ingredients,
        RecipeRepository recipes,
        RecipeMacroCalculator calculator,
        UnitWeightService unitWeights,
        NutritionEstimatorService estimator
    ) {
        this.ingredients = ingredients;
        this.recipes = recipes;
        this.calculator = calculator;
        this.unitWeights = unitWeights;
        this.estimator = estimator;
    }

    /** Nao grava a receita; so' pesos por unidade novos ficam em cache ({@code source = AI}). */
    @Transactional
    public Estimate estimate(List<RecipeIngredientRequest> requestLines) {
        List<RecipeIngredient> lines = new ArrayList<>();
        for (RecipeIngredientRequest line : requestLines) {
            Ingredient ingredient = ingredients.findById(line.ingredientId())
                .orElseThrow(() -> new ServiceException(
                    ErrorCode.LSA005_NOT_FOUND,
                    "Ingrediente nao encontrado: id " + line.ingredientId() + "."
                ));
            lines.add(new RecipeIngredient(ingredient, line.quantity(), line.unit()));
        }

        Breakdown breakdown = calculator.calculateDetailed(lines, unitWeights.resolve(lines));
        List<String> warnings = new ArrayList<>(breakdown.warnings());
        RecipeMacros macros = breakdown.macros();
        if (macros.kcal().compareTo(MIN_PLAUSIBLE_KCAL) < 0 || macros.kcal().compareTo(MAX_PLAUSIBLE_KCAL) > 0) {
            warnings.add("O total de " + macros.kcal().stripTrailingZeros().toPlainString()
                + " kcal está fora do intervalo habitual (50 a 1500 kcal). Confirma as quantidades.");
        }

        return new Estimate(
            macros.kcal(), macros.proteinPct(), macros.carbsPct(), macros.fatPct(), macros.fiberPct(),
            breakdown.lines().stream().map(Line::from).toList(),
            warnings,
            kcalSuggestions(lines)
        );
    }

    /**
     * Receitas com calculo automatico ({@code macros_override = false}):
     * compara o kcal gravado com o recalculado. So' grava com {@code apply = true}.
     * Receitas com valores manuais nunca sao tocadas.
     */
    @Transactional
    public List<RecalculationRow> recalculate(boolean apply) {
        List<RecalculationRow> rows = new ArrayList<>();
        for (Recipe recipe : recipes.findAll()) {
            if (recipe.macrosOverride() || recipe.status() == RecipeStatus.AI_GENERATED) {
                continue;
            }
            Breakdown breakdown = calculator.calculateDetailed(recipe.ingredients(), unitWeights.resolve(recipe.ingredients()));
            BigDecimal newKcal = breakdown.macros().kcal();
            boolean changed = recipe.kcal() == null || recipe.kcal().compareTo(newKcal) != 0;
            boolean applied = apply && changed && breakdown.warnings().isEmpty();
            if (applied) {
                recipe.applyCalculatedMacros(breakdown.macros());
            }
            if (changed || !breakdown.warnings().isEmpty()) {
                rows.add(new RecalculationRow(recipe.id(), recipe.name(), recipe.kcal(), newKcal, breakdown.warnings(), applied));
            }
        }
        return rows;
    }

    private List<KcalSuggestion> kcalSuggestions(List<RecipeIngredient> lines) {
        List<IngredientRef> missing = new ArrayList<>();
        for (RecipeIngredient line : lines) {
            Ingredient ingredient = line.ingredient();
            boolean noKcal = ingredient.kcalPer100g() == null || ingredient.kcalPer100g().signum() == 0;
            if (noKcal && missing.stream().noneMatch(ref -> ref.ingredientId().equals(ingredient.id()))) {
                missing.add(new IngredientRef(ingredient.id(), ingredient.name()));
            }
        }
        if (missing.isEmpty()) {
            return List.of();
        }
        var estimate = estimator.estimate(List.of(), missing);
        return missing.stream()
            .filter(ref -> estimate.kcalSuggestions().containsKey(ref.ingredientId()))
            .map(ref -> new KcalSuggestion(ref.ingredientId(), ref.ingredientName(), estimate.kcalSuggestions().get(ref.ingredientId())))
            .toList();
    }
}

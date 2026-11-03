package com.ottimizo.catalog;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Calcula os macros agregados de uma receita a partir das linhas de
 * {@link RecipeIngredient} (quantidade x nutricao por 100 g/ml de cada
 * {@link Ingredient}) — o motor "anti-alucinacao" descrito em F2-ADM-05: os
 * macros da receita nunca sao inventados pela IA, sao sempre derivados de
 * dados curados pelo admin (ou de um override manual explicito, aplicado
 * fora desta classe em {@link Recipe#applyOverrideMacros}).
 *
 * <p>Conversao para gramas: {@code g/kg/ml/l} sao determinísticos (kg e l
 * tratados como 1000x a unidade base; 1 l ~= 1000 g, aproximacao aceitavel
 * em MVP). Qualquer outra unidade (ex. "unidade", "fatia") usa o peso de
 * {@link UnitWeights}; se nao houver peso conhecido a linha NAO entra na
 * soma e gera um aviso -- nunca se assume 1 g.
 */
@Component
public class RecipeMacroCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal KCAL_PER_GRAM_PROTEIN = BigDecimal.valueOf(4);
    private static final BigDecimal KCAL_PER_GRAM_CARBS = BigDecimal.valueOf(4);
    private static final BigDecimal KCAL_PER_GRAM_FAT = BigDecimal.valueOf(9);
    private static final BigDecimal KCAL_PER_GRAM_FIBER = BigDecimal.valueOf(4);

    public enum Origin {
        DIRECT,
        TABLE,
        AI,
        MISSING
    }

    /** {@code gramsUsed} e' {@code null} quando a unidade nao tem peso conhecido ({@link Origin#MISSING}). */
    public record LineBreakdown(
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
    }

    public record Breakdown(RecipeMacros macros, List<LineBreakdown> lines, List<String> warnings) {
    }

    /** So' unidades metricas; qualquer outra unidade fica sem conversao (ver {@link #calculateDetailed}). */
    public RecipeMacros calculate(List<RecipeIngredient> lines) {
        return calculate(lines, UnitWeights.NONE);
    }

    public RecipeMacros calculate(List<RecipeIngredient> lines, UnitWeights weights) {
        return calculateDetailed(lines, weights).macros();
    }

    public Breakdown calculateDetailed(List<RecipeIngredient> lines, UnitWeights weights) {
        if (lines == null || lines.isEmpty()) {
            return new Breakdown(RecipeMacros.zero(), List.of(), List.of());
        }

        BigDecimal kcalTotal = BigDecimal.ZERO;
        BigDecimal proteinGrams = BigDecimal.ZERO;
        BigDecimal carbsGrams = BigDecimal.ZERO;
        BigDecimal fatGrams = BigDecimal.ZERO;
        BigDecimal fiberGrams = BigDecimal.ZERO;
        List<LineBreakdown> details = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        for (RecipeIngredient line : lines) {
            Ingredient ingredient = line.ingredient();
            if (ingredient == null || line.quantity() == null) {
                continue;
            }

            Origin origin;
            BigDecimal grams;
            if (UnitWeights.isMetric(line.unit())) {
                origin = Origin.DIRECT;
                grams = toGramsEquivalent(line.quantity(), line.unit());
            } else {
                var weight = weights.find(ingredient.id(), line.unit());
                if (weight.isPresent()) {
                    origin = weight.get().source() == IngredientUnitWeight.Source.AI ? Origin.AI : Origin.TABLE;
                    grams = line.quantity().multiply(weight.get().grams());
                } else {
                    origin = Origin.MISSING;
                    grams = null;
                }
            }

            String lineWarning = null;
            if (grams == null) {
                lineWarning = "Sem peso conhecido para \"" + line.unit() + "\" de " + ingredient.name() + "; linha fora do cálculo.";
            } else if (nonNull(ingredient.kcalPer100g()).signum() == 0) {
                lineWarning = ingredient.name() + " não tem calorias registadas.";
            } else if (isLargeBulkUnit(line.unit()) && line.quantity().compareTo(BigDecimal.ONE) > 0) {
                lineWarning = "Quantidade invulgar: " + line.quantity().stripTrailingZeros().toPlainString() + " " + line.unit() + " de " + ingredient.name() + ".";
            }
            if (lineWarning != null) {
                warnings.add(lineWarning);
            }

            BigDecimal lineKcal = BigDecimal.ZERO;
            if (grams != null) {
                BigDecimal factor = grams.divide(HUNDRED, 6, RoundingMode.HALF_UP);
                lineKcal = nonNull(ingredient.kcalPer100g()).multiply(factor);
                kcalTotal = kcalTotal.add(lineKcal);
                proteinGrams = proteinGrams.add(nonNull(ingredient.proteinPer100g()).multiply(factor));
                carbsGrams = carbsGrams.add(nonNull(ingredient.carbsPer100g()).multiply(factor));
                fatGrams = fatGrams.add(nonNull(ingredient.fatPer100g()).multiply(factor));
                fiberGrams = fiberGrams.add(nonNull(ingredient.fiberPer100g()).multiply(factor));
            }
            details.add(new LineBreakdown(
                ingredient.id(),
                ingredient.name(),
                line.quantity(),
                line.unit(),
                nonNull(ingredient.kcalPer100g()),
                grams == null ? null : grams.setScale(2, RoundingMode.HALF_UP),
                lineKcal.setScale(2, RoundingMode.HALF_UP),
                origin,
                lineWarning
            ));
        }

        kcalTotal = kcalTotal.setScale(2, RoundingMode.HALF_UP);

        RecipeMacros macros = new RecipeMacros(
            kcalTotal,
            percentOfKcal(proteinGrams, KCAL_PER_GRAM_PROTEIN, kcalTotal),
            percentOfKcal(carbsGrams, KCAL_PER_GRAM_CARBS, kcalTotal),
            percentOfKcal(fatGrams, KCAL_PER_GRAM_FAT, kcalTotal),
            percentOfKcal(fiberGrams, KCAL_PER_GRAM_FIBER, kcalTotal)
        );
        return new Breakdown(macros, details, warnings);
    }

    private int percentOfKcal(BigDecimal grams, BigDecimal kcalPerGram, BigDecimal kcalTotal) {
        if (kcalTotal == null || kcalTotal.signum() <= 0) {
            return 0;
        }
        BigDecimal contributionKcal = grams.multiply(kcalPerGram);
        int pct = contributionKcal
            .multiply(HUNDRED)
            .divide(kcalTotal, 0, RoundingMode.HALF_UP)
            .intValue();
        return Math.max(0, Math.min(100, pct));
    }

    private boolean isLargeBulkUnit(String unit) {
        String normalized = UnitWeights.normalize(unit);
        return normalized.equals("kg") || normalized.equals("l");
    }

    private BigDecimal toGramsEquivalent(BigDecimal quantity, String unit) {
        String normalized = unit == null ? "" : unit.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "kg", "l" -> quantity.multiply(BigDecimal.valueOf(1000));
            default -> quantity;
        };
    }

    private BigDecimal nonNull(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}

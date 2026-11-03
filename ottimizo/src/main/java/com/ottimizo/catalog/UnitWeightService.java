package com.ottimizo.catalog;

import com.ottimizo.catalog.NutritionEstimatorService.Estimate;
import com.ottimizo.catalog.NutritionEstimatorService.UnitQuery;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resolve o peso em gramas de unidades nao metricas (ovo, fatia...) para as
 * linhas de uma receita: primeiro na tabela {@code ingredient_unit_weights};
 * o que faltar e' estimado pela IA e guardado com {@code source = AI}, para
 * que a geracao de planos nao volte a chamar a IA para o mesmo par.
 * Nunca lanca: se a IA falhar, as linhas ficam sem conversao e o calculador
 * assinala-as em vez de assumir 1 g.
 */
@Service
public class UnitWeightService {

    private final IngredientUnitWeightRepository weights;
    private final NutritionEstimatorService estimator;

    public UnitWeightService(IngredientUnitWeightRepository weights, NutritionEstimatorService estimator) {
        this.weights = weights;
        this.estimator = estimator;
    }

    @Transactional
    public UnitWeights resolve(List<RecipeIngredient> lines) {
        Map<String, UnitWeights.Entry> known = loadKnown(lines);

        List<UnitQuery> missing = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (RecipeIngredient line : lines) {
            if (line.ingredient() == null || UnitWeights.isMetric(line.unit())) {
                continue;
            }
            String key = UnitWeights.key(line.ingredient().id(), line.unit());
            if (!known.containsKey(key) && seen.add(key)) {
                missing.add(new UnitQuery(line.ingredient().id(), line.ingredient().name(), UnitWeights.normalize(line.unit())));
            }
        }
        if (missing.isEmpty()) {
            return new UnitWeights(known);
        }

        Estimate estimate = estimator.estimate(missing, List.of());
        List<IngredientUnitWeight> created = new ArrayList<>();
        for (UnitQuery query : missing) {
            String key = UnitWeights.key(query.ingredientId(), query.unit());
            BigDecimal grams = estimate.weights().get(key);
            if (grams != null) {
                created.add(new IngredientUnitWeight(query.ingredientId(), query.unit(), grams, IngredientUnitWeight.Source.AI));
                known.put(key, new UnitWeights.Entry(grams, IngredientUnitWeight.Source.AI));
            }
        }
        weights.saveAll(created);
        return new UnitWeights(known);
    }

    private Map<String, UnitWeights.Entry> loadKnown(List<RecipeIngredient> lines) {
        Set<Long> ingredientIds = new HashSet<>();
        for (RecipeIngredient line : lines) {
            if (line.ingredient() != null && !UnitWeights.isMetric(line.unit())) {
                ingredientIds.add(line.ingredient().id());
            }
        }
        Map<String, UnitWeights.Entry> known = new HashMap<>();
        if (ingredientIds.isEmpty()) {
            return known;
        }
        for (IngredientUnitWeight row : weights.findByIngredientIdIn(ingredientIds)) {
            known.put(UnitWeights.key(row.ingredientId(), row.unit()), new UnitWeights.Entry(row.grams(), row.source()));
        }
        return known;
    }
}

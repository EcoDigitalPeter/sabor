package com.ottimizo.catalog;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Pesos em gramas por unidade nao metrica, ja resolvidos para um conjunto de linhas de receita. */
public final class UnitWeights {

    public static final UnitWeights NONE = new UnitWeights(Map.of());

    private static final Set<String> METRIC_UNITS = Set.of("g", "kg", "ml", "l");

    public record Entry(BigDecimal grams, IngredientUnitWeight.Source source) {
    }

    private final Map<String, Entry> entries;

    public UnitWeights(Map<String, Entry> entries) {
        this.entries = entries;
    }

    public static boolean isMetric(String unit) {
        return METRIC_UNITS.contains(normalize(unit));
    }

    public static String normalize(String unit) {
        return unit == null ? "" : unit.trim().toLowerCase(Locale.ROOT);
    }

    public static String key(Long ingredientId, String unit) {
        return ingredientId + "|" + normalize(unit);
    }

    public Optional<Entry> find(Long ingredientId, String unit) {
        return Optional.ofNullable(entries.get(key(ingredientId, unit)));
    }
}

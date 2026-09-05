package com.ottimizo.catalog;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Custo estimado de uma receita a partir de {@link Ingredient#referencePriceMt()}
 * (preco por {@link Ingredient#baseUnit()}) — mesma logica ja usada em
 * {@code ShoppingListService#estimateCost} para a lista de compras, aqui
 * aplicada por linha de {@link RecipeIngredient} em vez de item agregado.
 * Linha sem preco de referencia ou com unidade de familia diferente da
 * {@code baseUnit} do ingrediente fica de fora da soma (mesmo criterio
 * best-effort da lista de compras: nunca falha a receita toda por faltar
 * preco numa linha). Devolve {@code null} quando NENHUMA linha tem custo
 * conhecido, para distinguir "sem dados de custo" de "receita que custa
 * mesmo 0 MT".
 */
@Component
public class RecipeCostCalculator {

    public BigDecimal calculate(List<RecipeIngredient> lines) {
        if (lines == null || lines.isEmpty()) {
            return null;
        }
        BigDecimal total = null;
        for (RecipeIngredient line : lines) {
            Ingredient ingredient = line.ingredient();
            if (ingredient == null || line.quantity() == null) {
                continue;
            }
            BigDecimal cost = estimateCost(ingredient, canonicalUnit(line.unit()), line.quantity());
            if (cost == null) {
                continue;
            }
            total = total == null ? cost : total.add(cost);
        }
        return total;
    }

    private BigDecimal estimateCost(Ingredient ingredient, String unit, BigDecimal quantity) {
        BigDecimal price = ingredient.referencePriceMt();
        if (price == null) {
            return null;
        }
        String baseCanonical = canonicalUnit(ingredient.baseUnit());
        if (!baseCanonical.equals(unit)) {
            return null;
        }
        BigDecimal baseFactor = unitFactor(ingredient.baseUnit());
        BigDecimal quantityInBaseUnits = quantity.divide(baseFactor, 6, RoundingMode.HALF_UP);
        return price.multiply(quantityInBaseUnits).setScale(2, RoundingMode.HALF_UP);
    }

    private String canonicalUnit(String rawUnit) {
        String normalized = rawUnit == null ? "" : rawUnit.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "kg", "g" -> "g";
            case "l", "ml" -> "ml";
            default -> normalized;
        };
    }

    private BigDecimal unitFactor(String rawUnit) {
        String normalized = rawUnit == null ? "" : rawUnit.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "kg", "l" -> BigDecimal.valueOf(1000);
            default -> BigDecimal.ONE;
        };
    }
}

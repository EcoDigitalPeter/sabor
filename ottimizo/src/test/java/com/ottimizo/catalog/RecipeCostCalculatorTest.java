package com.ottimizo.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecipeCostCalculatorTest {

    private final RecipeCostCalculator calculator = new RecipeCostCalculator();

    @Test
    void calculate_emptyIngredientList_returnsNull() {
        assertThat(calculator.calculate(List.of())).isNull();
    }

    @Test
    void calculate_nullIngredientList_returnsNull() {
        assertThat(calculator.calculate(null)).isNull();
    }

    @Test
    void calculate_singleIngredientSameUnitAsBase_multipliesPriceByQuantity() {
        // Arroz: 50 MT/kg, usado 500 g -> 0.5 kg -> 25 MT.
        Ingredient arroz = ingredient("Arroz", "kg", "50");
        RecipeIngredient line = new RecipeIngredient(arroz, new BigDecimal("500"), "g");

        BigDecimal cost = calculator.calculate(List.of(line));

        assertThat(cost).isEqualByComparingTo("25.00");
    }

    @Test
    void calculate_sumsMultipleIngredients() {
        Ingredient arroz = ingredient("Arroz", "kg", "50");
        Ingredient oleo = ingredient("Oleo de cozinha", "l", "120");
        RecipeIngredient arrozLine = new RecipeIngredient(arroz, new BigDecimal("1000"), "g");
        RecipeIngredient oleoLine = new RecipeIngredient(oleo, new BigDecimal("500"), "ml");

        BigDecimal cost = calculator.calculate(List.of(arrozLine, oleoLine));

        // Arroz: 1kg * 50 = 50. Oleo: 0.5l * 120 = 60. Total = 110.
        assertThat(cost).isEqualByComparingTo("110.00");
    }

    @Test
    void calculate_ingredientWithoutReferencePrice_isSkipped() {
        Ingredient semPreco = ingredient("Sal", "g", null);
        RecipeIngredient line = new RecipeIngredient(semPreco, new BigDecimal("10"), "g");

        assertThat(calculator.calculate(List.of(line))).isNull();
    }

    @Test
    void calculate_unitFamilyMismatchWithBaseUnit_isSkipped() {
        // baseUnit "unidade" nao e' da mesma familia que "g" -- sem conversao possivel.
        Ingredient ovo = ingredient("Ovo", "unidade", "10");
        RecipeIngredient line = new RecipeIngredient(ovo, new BigDecimal("100"), "g");

        assertThat(calculator.calculate(List.of(line))).isNull();
    }

    @Test
    void calculate_partialData_sumsOnlyKnownCosts() {
        Ingredient arroz = ingredient("Arroz", "kg", "50");
        Ingredient semPreco = ingredient("Sal", "g", null);
        RecipeIngredient arrozLine = new RecipeIngredient(arroz, new BigDecimal("1000"), "g");
        RecipeIngredient semPrecoLine = new RecipeIngredient(semPreco, new BigDecimal("5"), "g");

        BigDecimal cost = calculator.calculate(List.of(arrozLine, semPrecoLine));

        assertThat(cost).isEqualByComparingTo("50.00");
    }

    @Test
    void calculate_ignoresLineWithNullIngredient() {
        RecipeIngredient lineWithoutIngredient = new RecipeIngredient(null, new BigDecimal("100"), "g");

        assertThat(calculator.calculate(List.of(lineWithoutIngredient))).isNull();
    }

    private Ingredient ingredient(String name, String baseUnit, String referencePriceMt) {
        return new Ingredient(
            name,
            "geral",
            baseUnit,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            referencePriceMt == null ? null : new BigDecimal(referencePriceMt)
        );
    }
}

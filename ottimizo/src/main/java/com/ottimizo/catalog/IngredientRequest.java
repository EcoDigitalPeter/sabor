package com.ottimizo.catalog;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

public record IngredientRequest(
    @NotBlank(message = "Indique o nome do ingrediente.") String name,
    @NotBlank(message = "Indique a categoria do ingrediente.") String category,
    @NotBlank(message = "Indique a unidade base do ingrediente.") String baseUnit,
    @NotNull(message = "Indique as calorias por 100g.") @DecimalMin(value = "0", message = "As calorias não podem ser negativas.") @DecimalMax(value = "900", message = "As calorias excedem o limite permitido.") BigDecimal kcalPer100g,
    @NotNull(message = "Indique a proteína por 100g.") @DecimalMin(value = "0", message = "A proteína não pode ser negativa.") BigDecimal proteinPer100g,
    @NotNull(message = "Indique os hidratos por 100g.") @DecimalMin(value = "0", message = "Os hidratos não podem ser negativos.") BigDecimal carbsPer100g,
    @NotNull(message = "Indique a gordura por 100g.") @DecimalMin(value = "0", message = "A gordura não pode ser negativa.") BigDecimal fatPer100g,
    @NotNull(message = "Indique a fibra por 100g.") @DecimalMin(value = "0", message = "A fibra não pode ser negativa.") BigDecimal fiberPer100g,
    @Positive(message = "O preço de referência deve ser superior a 0.") BigDecimal referencePriceMt,
    @Size(max = 60, message = "A unidade de compra deve ter no maximo 60 caracteres.") String purchaseUnitLabel,
    @Positive(message = "As unidades por embalagem devem ser superiores a 0.") BigDecimal unitsPerPackage,
    boolean active,
    boolean containsGluten
) {
}

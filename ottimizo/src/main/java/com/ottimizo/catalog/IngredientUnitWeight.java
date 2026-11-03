package com.ottimizo.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Peso em gramas de uma unidade nao metrica (ex. "unidade", "fatia") de um ingrediente. */
@Entity
@Table(name = "ingredient_unit_weights")
public class IngredientUnitWeight {

    public enum Source {
        ADMIN,
        AI
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ingredient_id", nullable = false)
    private Long ingredientId;

    @Column(nullable = false)
    private String unit;

    @Column(nullable = false)
    private BigDecimal grams;

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(nullable = false)
    private Source source;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    protected IngredientUnitWeight() {
    }

    public IngredientUnitWeight(Long ingredientId, String unit, BigDecimal grams, Source source) {
        this.ingredientId = ingredientId;
        this.unit = unit;
        this.grams = grams;
        this.source = source;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = OffsetDateTime.now();
    }

    public Long ingredientId() {
        return ingredientId;
    }

    public String unit() {
        return unit;
    }

    public BigDecimal grams() {
        return grams;
    }

    public Source source() {
        return source;
    }
}

package com.ottimizo.catalog;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IngredientUnitWeightRepository extends JpaRepository<IngredientUnitWeight, Long> {

    List<IngredientUnitWeight> findByIngredientIdIn(Collection<Long> ingredientIds);
}

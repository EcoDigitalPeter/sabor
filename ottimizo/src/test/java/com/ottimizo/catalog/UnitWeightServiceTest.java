package com.ottimizo.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ottimizo.catalog.NutritionEstimatorService.Estimate;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class UnitWeightServiceTest {

    @Mock
    private IngredientUnitWeightRepository weights;
    @Mock
    private NutritionEstimatorService estimator;

    @InjectMocks
    private UnitWeightService service;

    @Test
    void resolve_soUnidadesMetricas_naoConsultaNemChamaIA() {
        RecipeIngredient line = new RecipeIngredient(ingredient(5L, "Ovo"), new BigDecimal("100"), "g");

        UnitWeights result = service.resolve(List.of(line));

        assertThat(result.find(5L, "g")).isEmpty();
        verifyNoInteractions(weights, estimator);
    }

    @Test
    void resolve_pesoJaNaTabela_naoChamaIA() {
        RecipeIngredient line = new RecipeIngredient(ingredient(5L, "Ovo"), new BigDecimal("2"), "unidade");
        when(weights.findByIngredientIdIn(anyCollection()))
            .thenReturn(List.of(new IngredientUnitWeight(5L, "unidade", new BigDecimal("50"), IngredientUnitWeight.Source.ADMIN)));

        UnitWeights result = service.resolve(List.of(line));

        assertThat(result.find(5L, "unidade")).isPresent();
        assertThat(result.find(5L, "Unidade").get().grams()).isEqualByComparingTo("50");
        verifyNoInteractions(estimator);
    }

    @Test
    void resolve_pesoEmFalta_pedeAIEGuardaComoAI() {
        RecipeIngredient line = new RecipeIngredient(ingredient(5L, "Ovo"), new BigDecimal("2"), "unidade");
        when(weights.findByIngredientIdIn(anyCollection())).thenReturn(List.of());
        when(estimator.estimate(anyList(), anyList()))
            .thenReturn(new Estimate(Map.of(UnitWeights.key(5L, "unidade"), new BigDecimal("50")), Map.of(), false));

        UnitWeights result = service.resolve(List.of(line));

        assertThat(result.find(5L, "unidade").get().source()).isEqualTo(IngredientUnitWeight.Source.AI);
        ArgumentCaptor<List<IngredientUnitWeight>> saved = ArgumentCaptor.forClass(List.class);
        verify(weights).saveAll(saved.capture());
        assertThat(saved.getValue()).hasSize(1);
        assertThat(saved.getValue().get(0).source()).isEqualTo(IngredientUnitWeight.Source.AI);
    }

    @Test
    void resolve_iaIndisponivel_naoGravaENaoAssumeGramas() {
        RecipeIngredient line = new RecipeIngredient(ingredient(5L, "Ovo"), new BigDecimal("2"), "unidade");
        when(weights.findByIngredientIdIn(anyCollection())).thenReturn(List.of());
        when(estimator.estimate(anyList(), anyList())).thenReturn(Estimate.failed());

        UnitWeights result = service.resolve(List.of(line));

        assertThat(result.find(5L, "unidade")).isEmpty();
        verify(weights).saveAll(List.of());
        verify(weights, never()).save(any());
    }

    private Ingredient ingredient(Long id, String name) {
        Ingredient ingredient = new Ingredient(
            name, "geral", "g", new BigDecimal("143"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null
        );
        ReflectionTestUtils.setField(ingredient, "id", id);
        return ingredient;
    }
}

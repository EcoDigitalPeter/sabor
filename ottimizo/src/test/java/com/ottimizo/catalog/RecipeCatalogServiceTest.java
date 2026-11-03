package com.ottimizo.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.ottimizo.profile.ClientProfile;
import com.ottimizo.profile.HealthCondition;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class RecipeCatalogServiceTest {

    @Mock
    private RecipeRepository recipeRepository;

    private RecipeCatalogService service;

    @BeforeEach
    void setUp() {
        service = new RecipeCatalogService(recipeRepository);
    }

    /**
     * {@code eligibleForAiComposition} e' usada por {@code AiMealPlanService}/
     * {@code AdHocRecipeService} desde que a decisao de filtrar por doenca/
     * alergia/exclusao passou a ser delegada ao prompt da IA -- confirma que
     * nao filtra nenhuma das duas.
     */
    @Test
    void eligibleForAiComposition_naoFiltraPorGlutenNemAlergia() {
        Recipe semGluten = recipe(1L, "Arroz com frango", List.of("sem_gluten"), List.of());
        Recipe comGluten = recipe(2L, "Pao", List.of(), List.of());
        Recipe comAmendoim = recipe(3L, "Bolo de amendoim", List.of("sem_gluten"), List.of("Amendoim"));
        when(recipeRepository.findByStatus(RecipeStatus.PUBLISHED)).thenReturn(List.of(semGluten, comGluten, comAmendoim));

        ClientProfile profile = new ClientProfile(10L);
        ReflectionTestUtils.setField(profile, "healthConditions", List.of(HealthCondition.DOENCA_CELIACA.name()));
        ReflectionTestUtils.setField(profile, "allergies", List.of("amendoim"));

        List<Recipe> result = service.eligibleForAiComposition(profile, Set.of(), Set.of());

        assertThat(result).containsExactlyInAnyOrder(semGluten, comGluten, comAmendoim);
    }

    @Test
    void eligibleForAiComposition_aindaExcluiDislikedEOrdenaLikedPrimeiro() {
        Recipe a = recipe(1L, "Receita A", List.of(), List.of());
        Recipe b = recipe(2L, "Receita B", List.of(), List.of());
        Recipe c = recipe(3L, "Receita C", List.of(), List.of());
        when(recipeRepository.findByStatus(RecipeStatus.PUBLISHED)).thenReturn(List.of(a, b, c));

        List<Recipe> result = service.eligibleForAiComposition(null, Set.of(3L), Set.of(2L));

        assertThat(result).containsExactly(c, a);
    }

    /**
     * Regressao: {@link RecipeCatalogService#eligibleFor} (usado so' por
     * {@code MealPlanSwapService}, que nao tem IA nenhuma a compensar) tem de
     * continuar a filtrar exactamente como antes -- so' {@code #eligibleForAiComposition}
     * deixou de filtrar.
     */
    @Test
    void eligibleFor_continuaAFiltrarGlutenEAlergia() {
        Recipe semGluten = recipe(1L, "Arroz com frango", List.of("sem_gluten"), List.of());
        Recipe comGluten = recipe(2L, "Pao", List.of(), List.of());
        Recipe comAmendoim = recipe(3L, "Bolo de amendoim", List.of("sem_gluten"), List.of("Amendoim"));
        when(recipeRepository.findByStatus(RecipeStatus.PUBLISHED)).thenReturn(List.of(semGluten, comGluten, comAmendoim));

        ClientProfile profile = new ClientProfile(10L);
        ReflectionTestUtils.setField(profile, "healthConditions", List.of(HealthCondition.DOENCA_CELIACA.name()));
        ReflectionTestUtils.setField(profile, "allergies", List.of("amendoim"));

        List<Recipe> result = service.eligibleFor(profile, Set.of(), Set.of());

        assertThat(result).containsExactly(semGluten);
    }

    private Recipe recipe(long id, String name, List<String> healthTags, List<String> ingredientNames) {
        Recipe recipe = new Recipe(name, "descricao", "almoco", null, 15, 2, null, healthTags);
        ReflectionTestUtils.setField(recipe, "id", id);
        recipe.publish();
        List<RecipeIngredient> ingredients = ingredientNames.stream()
            .map(ingredientName -> new RecipeIngredient(ingredient(ingredientName), BigDecimal.TEN, "g"))
            .toList();
        ReflectionTestUtils.setField(recipe, "ingredients", ingredients);
        return recipe;
    }

    private Ingredient ingredient(String name) {
        return new Ingredient(
            name,
            "base",
            "g",
            BigDecimal.valueOf(100),
            BigDecimal.TEN,
            BigDecimal.TEN,
            BigDecimal.ONE,
            BigDecimal.ONE,
            null,
            false
        );
    }
}

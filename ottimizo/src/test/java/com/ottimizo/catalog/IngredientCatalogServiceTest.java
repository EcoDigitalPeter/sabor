package com.ottimizo.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.ottimizo.profile.ClientProfile;
import com.ottimizo.profile.HealthCondition;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class IngredientCatalogServiceTest {

    @Mock
    private IngredientRepository ingredients;

    private IngredientCatalogService service;

    @BeforeEach
    void setUp() {
        service = new IngredientCatalogService(ingredients);
    }

    /**
     * A doenca celiaca/alergia/exclusao deixaram de ser filtradas aqui --
     * essa decisao passou a ser delegada ao prompt da IA (ver
     * {@code AiMealPlanService}/{@code AdHocRecipeService}), validada depois
     * por {@code MealSafetyCheckerService}. So' {@code active=true} continua
     * a ser filtro duro nesta classe.
     */
    @Test
    void eligibleFor_filtraApenasActivos_naoFiltraDoencaAlergiaOuExclusao() {
        Ingredient arroz = ingredient(1L, "Arroz", true, false);
        Ingredient amendoim = ingredient(2L, "Amendoim", true, false);
        Ingredient farinhaTrigo = ingredient(3L, "Farinha de trigo", true, true);
        Ingredient refrigerante = ingredient(4L, "Refrigerante", true, false);
        Ingredient inactivo = ingredient(5L, "Ingrediente antigo", false, false);
        when(ingredients.findByActiveTrue()).thenReturn(List.of(arroz, amendoim, farinhaTrigo, refrigerante));

        ClientProfile profile = new ClientProfile(10L);
        ReflectionTestUtils.setField(profile, "healthConditions", List.of(HealthCondition.DOENCA_CELIACA.name()));
        ReflectionTestUtils.setField(profile, "allergies", List.of("amendoim"));
        ReflectionTestUtils.setField(profile, "foodExclusions", List.of(" refrigerante "));

        List<Ingredient> result = service.eligibleFor(profile);

        assertThat(result).containsExactly(arroz, amendoim, farinhaTrigo, refrigerante);
        assertThat(result).doesNotContain(inactivo);
    }

    private Ingredient ingredient(long id, String name, boolean active, boolean containsGluten) {
        Ingredient ingredient = new Ingredient(
            name,
            "base",
            "g",
            BigDecimal.valueOf(100),
            BigDecimal.TEN,
            BigDecimal.TEN,
            BigDecimal.ONE,
            BigDecimal.ONE,
            null,
            containsGluten
        );
        ReflectionTestUtils.setField(ingredient, "id", id);
        ReflectionTestUtils.setField(ingredient, "active", active);
        return ingredient;
    }
}

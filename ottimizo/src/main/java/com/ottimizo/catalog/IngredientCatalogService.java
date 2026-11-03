package com.ottimizo.catalog;

import com.ottimizo.profile.ClientProfile;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Paleta de ingredientes activos que a IA pode usar para compor receitas
 * novas. E' o par de {@link RecipeCatalogService#eligibleForAiComposition},
 * mas ao nivel dos ingredientes: so filtra por {@code active=true}. NAO
 * filtra por doenca de saude (gluten) nem por alergia/exclusao alimentar do
 * perfil -- essa decisao de seguranca passa a ser delegada ao prompt da IA
 * (que recebe o perfil de seguranca do cliente e o {@code containsGluten} de
 * cada ingrediente), validada depois por {@code MealSafetyCheckerService}.
 */
@Service
public class IngredientCatalogService {

    private final IngredientRepository ingredients;

    public IngredientCatalogService(IngredientRepository ingredients) {
        this.ingredients = ingredients;
    }

    @Transactional(readOnly = true)
    public List<Ingredient> eligibleFor(ClientProfile profile) {
        return ingredients.findByActiveTrue();
    }
}

package com.ottimizo.catalog;

import com.ottimizo.profile.ClientProfile;
import com.ottimizo.profile.HealthCondition;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Paleta segura de ingredientes que a IA pode usar para compor receitas novas.
 * E' o par de {@link RecipeCatalogService}, mas ao nivel dos ingredientes: a IA
 * so recebe ids activos e ja filtrados por alergias/exclusoes e gluten.
 */
@Service
public class IngredientCatalogService {

    private final IngredientRepository ingredients;

    public IngredientCatalogService(IngredientRepository ingredients) {
        this.ingredients = ingredients;
    }

    @Transactional(readOnly = true)
    public List<Ingredient> eligibleFor(ClientProfile profile) {
        boolean requiresGlutenFree = hasHealthCondition(profile, HealthCondition.DOENCA_CELIACA);
        Set<String> exclusionTerms = exclusionTerms(profile);

        return ingredients.findByActiveTrue().stream()
            .filter(ingredient -> !requiresGlutenFree || !ingredient.containsGluten())
            .filter(ingredient -> !exclusionTerms.contains(normalize(ingredient.name())))
            .toList();
    }

    private boolean hasHealthCondition(ClientProfile profile, HealthCondition condition) {
        return profile != null
            && profile.healthConditions() != null
            && profile.healthConditions().contains(condition.name());
    }

    private Set<String> exclusionTerms(ClientProfile profile) {
        if (profile == null) {
            return Set.of();
        }
        Set<String> terms = new HashSet<>();
        addTerms(terms, profile.allergies());
        addTerms(terms, profile.foodExclusions());
        return terms;
    }

    private void addTerms(Set<String> terms, List<String> values) {
        if (values == null) {
            return;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                terms.add(normalize(value));
            }
        }
    }

    private String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }
}

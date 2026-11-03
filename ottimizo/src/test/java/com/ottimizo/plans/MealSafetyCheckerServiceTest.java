package com.ottimizo.plans;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ottimizo.catalog.Ingredient;
import com.ottimizo.catalog.Recipe;
import com.ottimizo.catalog.RecipeIngredient;
import com.ottimizo.profile.ClientProfile;
import com.ottimizo.profile.HealthCondition;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class MealSafetyCheckerServiceTest {

    @Mock
    private AiPromptService aiPromptService;
    @Mock
    private ChatClient.Builder chatClientBuilder;
    @Mock
    private ChatClient chatClient;
    @Mock
    private ChatClient.ChatClientRequestSpec requestSpec;
    @Mock
    private ChatClient.CallResponseSpec callResponseSpec;

    private MealSafetyCheckerService service;

    @BeforeEach
    void setUp() {
        when(chatClientBuilder.build()).thenReturn(chatClient);
        service = new MealSafetyCheckerService(aiPromptService, chatClientBuilder, new ObjectMapper());
    }

    @Test
    void check_semEntradas_devolveOkSemChamarIA() {
        MealSafetyCheckerService.CheckResult result = service.check(profileWith(List.of(), List.of()), List.of());

        assertThat(result.valid()).isTrue();
        assertThat(result.issues()).isEmpty();
        assertThat(result.checkerUnavailable()).isFalse();
        verifyNoInteractions(chatClient);
    }

    @Test
    void check_respostaValida_devolveValidTrue() {
        when(aiPromptService.getContent(PromptKey.MEAL_SAFETY_CHECKER_SYSTEM)).thenReturn("system prompt");
        stubChatClient("""
            {"valid":true,"issues":[]}
            """);

        MealSafetyCheckerService.CheckResult result = service.check(
            profileWith(List.of(), List.of()),
            List.of(new MealSafetyCheckerService.MealEntryForCheck(1, MealSlot.JANTAR, recipe(45L, "Frango grelhado", List.of())))
        );

        assertThat(result.valid()).isTrue();
        assertThat(result.issues()).isEmpty();
        assertThat(result.checkerUnavailable()).isFalse();
        verify(callResponseSpec, times(1)).content();
    }

    @Test
    void check_respostaComIssues_devolveInvalidComProblemas() {
        when(aiPromptService.getContent(PromptKey.MEAL_SAFETY_CHECKER_SYSTEM)).thenReturn("system prompt");
        stubChatClient("""
            {"valid":false,"issues":[{"day":3,"mealSlot":"LANCHE","recipeId":45,"reason":"contem amendoim, cliente e alergico"}]}
            """);

        MealSafetyCheckerService.CheckResult result = service.check(
            profileWith(List.of(), List.of("amendoim")),
            List.of(new MealSafetyCheckerService.MealEntryForCheck(3, MealSlot.LANCHE, recipe(45L, "Bolo de amendoim", List.of("Amendoim"))))
        );

        assertThat(result.valid()).isFalse();
        assertThat(result.issues()).hasSize(1);
        MealSafetyCheckerService.CheckIssue issue = result.issues().get(0);
        assertThat(issue.day()).isEqualTo(3);
        assertThat(issue.mealSlot()).isEqualTo(MealSlot.LANCHE);
        assertThat(issue.recipeId()).isEqualTo(45L);
        assertThat(issue.reason()).contains("amendoim");
    }

    @Test
    void check_esgotaTentativasSemRespostaValida_devolveCheckerUnavailableFailFechado() {
        when(aiPromptService.getContent(PromptKey.MEAL_SAFETY_CHECKER_SYSTEM)).thenReturn("system prompt");
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenThrow(new RuntimeException("IA indisponivel"));

        MealSafetyCheckerService.CheckResult result = service.check(
            profileWith(List.of(), List.of()),
            List.of(new MealSafetyCheckerService.MealEntryForCheck(1, MealSlot.JANTAR, recipe(45L, "Frango grelhado", List.of())))
        );

        assertThat(result.valid()).isFalse();
        assertThat(result.checkerUnavailable()).isTrue();
        verify(callResponseSpec, times(2)).content();
    }

    @Test
    void check_promptDeUtilizador_inclueRestricoesDoPerfilEEntradas() {
        when(aiPromptService.getContent(PromptKey.MEAL_SAFETY_CHECKER_SYSTEM)).thenReturn("system prompt");
        stubChatClient("""
            {"valid":true,"issues":[]}
            """);
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);

        service.check(
            profileWith(List.of(HealthCondition.DOENCA_CELIACA.name()), List.of("amendoim")),
            List.of(new MealSafetyCheckerService.MealEntryForCheck(2, MealSlot.ALMOCO, recipe(7L, "Caril de amendoim", List.of("Amendoim"))))
        );

        verify(requestSpec).user(userCaptor.capture());
        String userPrompt = userCaptor.getValue();
        assertThat(userPrompt).contains("DOENCA_CELIACA");
        assertThat(userPrompt).contains("amendoim");
        assertThat(userPrompt).contains("recipeId=7");
        assertThat(userPrompt).contains("Caril de amendoim");
        assertThat(userPrompt).contains("Amendoim");
    }

    private void stubChatClient(String answer) {
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn(answer);
    }

    private ClientProfile profileWith(List<String> healthConditions, List<String> allergies) {
        ClientProfile profile = new ClientProfile(10L);
        ReflectionTestUtils.setField(profile, "healthConditions", healthConditions);
        ReflectionTestUtils.setField(profile, "allergies", allergies);
        return profile;
    }

    private Recipe recipe(long id, String name, List<String> ingredientNames) {
        Recipe recipe = new Recipe(name, "descricao", "almoco", null, 15, 1, null, List.of());
        ReflectionTestUtils.setField(recipe, "id", id);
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

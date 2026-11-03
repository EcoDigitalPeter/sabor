package com.ottimizo.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ottimizo.catalog.NutritionEstimatorService.Estimate;
import com.ottimizo.catalog.NutritionEstimatorService.IngredientRef;
import com.ottimizo.catalog.NutritionEstimatorService.UnitQuery;
import com.ottimizo.plans.AiPromptService;
import com.ottimizo.plans.PromptKey;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;

@ExtendWith(MockitoExtension.class)
class NutritionEstimatorServiceTest {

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

    private NutritionEstimatorService service;

    @BeforeEach
    void setUp() {
        when(chatClientBuilder.build()).thenReturn(chatClient);
        service = new NutritionEstimatorService(aiPromptService, chatClientBuilder, new ObjectMapper());
    }

    @Test
    void estimate_semPedidos_naoChamaIA() {
        Estimate estimate = service.estimate(List.of(), List.of());

        assertThat(estimate.unavailable()).isFalse();
        assertThat(estimate.weights()).isEmpty();
        verifyNoInteractions(chatClient);
    }

    @Test
    void estimate_respostaValida_devolvePesosEKcalPedidos() {
        when(aiPromptService.getContent(PromptKey.UNIT_WEIGHT_ESTIMATOR_SYSTEM)).thenReturn("system prompt");
        stubChatClient("""
            {"weights":[{"ingredientId":5,"unit":"unidade","gramsPerUnit":50}],
             "kcalSuggestions":[{"ingredientId":13,"kcalPer100g":250}]}
            """);

        Estimate estimate = service.estimate(
            List.of(new UnitQuery(5L, "Ovo", "unidade")),
            List.of(new IngredientRef(13L, "Pao integral"))
        );

        assertThat(estimate.unavailable()).isFalse();
        assertThat(estimate.weights().get(UnitWeights.key(5L, "unidade"))).isEqualByComparingTo("50");
        assertThat(estimate.kcalSuggestions().get(13L)).isEqualByComparingTo("250");
    }

    @Test
    void estimate_ignoraParesNaoPedidosEValoresImplausiveis() {
        when(aiPromptService.getContent(PromptKey.UNIT_WEIGHT_ESTIMATOR_SYSTEM)).thenReturn("system prompt");
        stubChatClient("""
            {"weights":[{"ingredientId":5,"unit":"unidade","gramsPerUnit":0},
                        {"ingredientId":99,"unit":"fatia","gramsPerUnit":30},
                        {"ingredientId":6,"unit":"colher","gramsPerUnit":99999}],
             "kcalSuggestions":[{"ingredientId":13,"kcalPer100g":5000}]}
            """);

        Estimate estimate = service.estimate(
            List.of(new UnitQuery(5L, "Ovo", "unidade"), new UnitQuery(6L, "Oleo", "colher")),
            List.of(new IngredientRef(13L, "Pao integral"))
        );

        assertThat(estimate.weights()).isEmpty();
        assertThat(estimate.kcalSuggestions()).isEmpty();
    }

    @Test
    void estimate_respostaInvalidaNasDuasTentativas_ficaIndisponivel() {
        when(aiPromptService.getContent(PromptKey.UNIT_WEIGHT_ESTIMATOR_SYSTEM)).thenReturn("system prompt");
        stubChatClient("{\"foo\":1}");

        Estimate estimate = service.estimate(List.of(new UnitQuery(5L, "Ovo", "unidade")), List.of());

        assertThat(estimate.unavailable()).isTrue();
        assertThat(estimate.weights()).isEmpty();
    }

    private void stubChatClient(String answer) {
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn(answer);
    }
}

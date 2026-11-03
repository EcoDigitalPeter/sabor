package com.ottimizo.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ottimizo.plans.AiPromptService;
import com.ottimizo.plans.PromptKey;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.stereotype.Service;

/**
 * IA "so' estima o que falta": peso em gramas por unidade nao metrica (ovo,
 * fatia, colher...) e sugestoes de kcal/100 g para ingredientes sem calorias.
 * O calculo final continua em {@link RecipeMacroCalculator}, com dados
 * curados -- a IA nunca devolve calorias de receita. Falha fechado: se nao
 * houver resposta valida apos {@link #ATTEMPTS} tentativas devolve
 * {@link Estimate#failed()}, e quem chama marca as linhas como "sem
 * conversao" em vez de assumir 1 g.
 */
@Service
public class NutritionEstimatorService {

    private static final Logger log = LoggerFactory.getLogger(NutritionEstimatorService.class);
    private static final int ATTEMPTS = 2;
    private static final BigDecimal MAX_GRAMS_PER_UNIT = BigDecimal.valueOf(2000);
    private static final BigDecimal MAX_KCAL_PER_100G = BigDecimal.valueOf(900);

    private static final String SCHEMA = """
        {
          "type": "object",
          "properties": {
            "weights": {
              "type": "array",
              "items": {
                "type": "object",
                "properties": {
                  "ingredientId": {"type": "integer"},
                  "unit": {"type": "string"},
                  "gramsPerUnit": {"type": "number"}
                },
                "required": ["ingredientId", "unit", "gramsPerUnit"],
                "additionalProperties": false
              }
            },
            "kcalSuggestions": {
              "type": "array",
              "items": {
                "type": "object",
                "properties": {
                  "ingredientId": {"type": "integer"},
                  "kcalPer100g": {"type": "number"}
                },
                "required": ["ingredientId", "kcalPer100g"],
                "additionalProperties": false
              }
            }
          },
          "required": ["weights", "kcalSuggestions"],
          "additionalProperties": false
        }
        """;

    public record UnitQuery(Long ingredientId, String ingredientName, String unit) {
    }

    public record IngredientRef(Long ingredientId, String ingredientName) {
    }

    /** {@code weights} indexado por {@link UnitWeights#key}; {@code kcalSuggestions} por ingredientId. */
    public record Estimate(Map<String, BigDecimal> weights, Map<Long, BigDecimal> kcalSuggestions, boolean unavailable) {
        public static Estimate empty() {
            return new Estimate(Map.of(), Map.of(), false);
        }

        public static Estimate failed() {
            return new Estimate(Map.of(), Map.of(), true);
        }
    }

    private final AiPromptService aiPromptService;
    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;

    public NutritionEstimatorService(
        AiPromptService aiPromptService,
        ChatClient.Builder chatClientBuilder,
        ObjectMapper objectMapper
    ) {
        this.aiPromptService = aiPromptService;
        this.chatClient = chatClientBuilder.build();
        this.objectMapper = objectMapper;
    }

    public Estimate estimate(List<UnitQuery> unitQueries, List<IngredientRef> missingKcal) {
        if (unitQueries.isEmpty() && missingKcal.isEmpty()) {
            return Estimate.empty();
        }
        Set<String> requested = new HashSet<>();
        unitQueries.forEach(query -> requested.add(UnitWeights.key(query.ingredientId(), query.unit())));
        Set<Long> requestedKcal = new HashSet<>();
        missingKcal.forEach(ref -> requestedKcal.add(ref.ingredientId()));

        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                String answer = chatClient.prompt()
                    .system(aiPromptService.getContent(PromptKey.UNIT_WEIGHT_ESTIMATOR_SYSTEM))
                    .user(userPrompt(unitQueries, missingKcal))
                    .options(responseOptions())
                    .call()
                    .content();
                Estimate parsed = parse(objectMapper.readTree(answer), requested, requestedKcal);
                if (parsed != null) {
                    log.info("Estimador nutricional: {} pesos e {} sugestoes de kcal, tentativa {}/{}",
                        parsed.weights().size(), parsed.kcalSuggestions().size(), attempt, ATTEMPTS);
                    return parsed;
                }
                log.warn("Estimador nutricional: tentativa {}/{} devolveu resposta estruturalmente invalida: {}",
                    attempt, ATTEMPTS, answer);
            } catch (Exception ex) {
                log.warn("Estimador nutricional: tentativa {}/{} falhou: {}", attempt, ATTEMPTS, ex.toString(), ex);
            }
        }
        log.warn("Estimador nutricional: esgotou {} tentativas sem resposta valida", ATTEMPTS);
        return Estimate.failed();
    }

    private Estimate parse(JsonNode parsed, Set<String> requested, Set<Long> requestedKcal) {
        if (parsed == null || !parsed.path("weights").isArray() || !parsed.path("kcalSuggestions").isArray()) {
            return null;
        }
        Map<String, BigDecimal> weights = new HashMap<>();
        for (JsonNode node : parsed.path("weights")) {
            if (!node.path("ingredientId").isNumber() || !node.path("unit").isTextual() || !node.path("gramsPerUnit").isNumber()) {
                continue;
            }
            String key = UnitWeights.key(node.path("ingredientId").asLong(), node.path("unit").asText());
            BigDecimal grams = node.path("gramsPerUnit").decimalValue();
            if (requested.contains(key) && grams.signum() > 0 && grams.compareTo(MAX_GRAMS_PER_UNIT) <= 0) {
                weights.put(key, grams);
            }
        }
        Map<Long, BigDecimal> kcal = new HashMap<>();
        for (JsonNode node : parsed.path("kcalSuggestions")) {
            if (!node.path("ingredientId").isNumber() || !node.path("kcalPer100g").isNumber()) {
                continue;
            }
            Long id = node.path("ingredientId").asLong();
            BigDecimal value = node.path("kcalPer100g").decimalValue();
            if (requestedKcal.contains(id) && value.signum() > 0 && value.compareTo(MAX_KCAL_PER_100G) <= 0) {
                kcal.put(id, value);
            }
        }
        return new Estimate(weights, kcal, false);
    }

    private OpenAiChatOptions responseOptions() {
        return OpenAiChatOptions.builder()
            .responseFormat(ResponseFormat.builder()
                .type(ResponseFormat.Type.JSON_SCHEMA)
                .jsonSchema(ResponseFormat.JsonSchema.builder()
                    .name("unit_weight_estimate")
                    .schema(SCHEMA)
                    .strict(true)
                    .build())
                .build())
            .build();
    }

    private String userPrompt(List<UnitQuery> unitQueries, List<IngredientRef> missingKcal) {
        StringBuilder weights = new StringBuilder();
        for (UnitQuery query : unitQueries) {
            weights.append("- ingredientId=").append(query.ingredientId())
                .append("; nome=").append(query.ingredientName())
                .append("; unidade=").append(query.unit()).append('\n');
        }
        StringBuilder kcal = new StringBuilder();
        for (IngredientRef ref : missingKcal) {
            kcal.append("- ingredientId=").append(ref.ingredientId())
                .append("; nome=").append(ref.ingredientName()).append('\n');
        }
        return """
            Pares (ingrediente, unidade) para estimar o peso em gramas de uma unidade:
            %s
            Ingredientes sem calorias registadas (sugere kcal por 100 g):
            %s
            """.formatted(
                weights.length() == 0 ? "(nenhum)\n" : weights,
                kcal.length() == 0 ? "(nenhum)\n" : kcal
            );
    }
}

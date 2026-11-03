package com.ottimizo.plans;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ottimizo.catalog.Recipe;
import com.ottimizo.profile.ClientProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.stereotype.Service;

/**
 * Segunda IA que valida, depois de {@link AiMealPlanService}/{@link AdHocRecipeService}
 * terem composto um candidato, se cada receita e' realmente segura para o
 * perfil do cliente (doenca/alergia/exclusao) e se nao ha repeticao excessiva
 * -- e' a rede de seguranca que substitui o filtro duro removido de
 * {@code RecipeCatalogService#eligibleForAiComposition}/
 * {@code IngredientCatalogService#eligibleFor} para estes dois fluxos.
 *
 * <p>Mesmo principio anti-alucinacao do resto do dominio, aplicado ao proprio
 * checker: falha fechado ({@link CheckResult#checkerUnavailable()}) se a
 * chamada ao checker nao devolver uma resposta estruturalmente valida apos
 * {@link #CHECK_ATTEMPTS} tentativas -- nunca assume "seguro" por falta de
 * resposta.
 */
@Service
public class MealSafetyCheckerService {

    private static final Logger log = LoggerFactory.getLogger(MealSafetyCheckerService.class);
    private static final int CHECK_ATTEMPTS = 2;

    private static final String CHECK_JSON_SCHEMA = """
        {
          "type": "object",
          "properties": {
            "valid": {"type": "boolean"},
            "issues": {
              "type": "array",
              "items": {
                "type": "object",
                "properties": {
                  "day": {"type": ["integer", "null"]},
                  "mealSlot": {"type": ["string", "null"]},
                  "recipeId": {"type": "integer"},
                  "reason": {"type": "string"}
                },
                "required": ["day", "mealSlot", "recipeId", "reason"],
                "additionalProperties": false
              }
            }
          },
          "required": ["valid", "issues"],
          "additionalProperties": false
        }
        """;

    private final AiPromptService aiPromptService;
    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;

    public MealSafetyCheckerService(
        AiPromptService aiPromptService,
        ChatClient.Builder chatClientBuilder,
        ObjectMapper objectMapper
    ) {
        this.aiPromptService = aiPromptService;
        this.chatClient = chatClientBuilder.build();
        this.objectMapper = objectMapper;
    }

    /** {@code day}/{@code mealSlot} ficam {@code null} no caso do pedido avulso (1 entrada so'). */
    public record MealEntryForCheck(Integer day, MealSlot mealSlot, Recipe recipe) {
    }

    public record CheckIssue(Integer day, MealSlot mealSlot, Long recipeId, String reason) {
    }

    /** {@code checkerUnavailable=true} quando o proprio checker esgotou tentativas sem resposta valida -- falha fechado, tratado como invalido. */
    public record CheckResult(boolean valid, List<CheckIssue> issues, boolean checkerUnavailable) {
        public static CheckResult ok() {
            return new CheckResult(true, List.of(), false);
        }
    }

    public CheckResult check(ClientProfile profile, List<MealEntryForCheck> entries) {
        if (entries.isEmpty()) {
            return CheckResult.ok();
        }
        for (int attempt = 1; attempt <= CHECK_ATTEMPTS; attempt++) {
            try {
                String answer = chatClient.prompt()
                    .system(systemPrompt())
                    .user(userPrompt(profile, entries))
                    .options(checkResponseOptions())
                    .call()
                    .content();
                JsonNode parsed = objectMapper.readTree(answer);
                CheckResult result = parseCheckResult(parsed);
                if (result != null) {
                    log.info("Checker de seguranca: {} entradas verificadas, valid={}, {} problema(s), tentativa {}/{}",
                        entries.size(), result.valid(), result.issues().size(), attempt, CHECK_ATTEMPTS);
                    return result;
                }
                log.warn("Checker de seguranca: tentativa {}/{} devolveu resposta estruturalmente invalida: {}",
                    attempt, CHECK_ATTEMPTS, answer);
            } catch (Exception ex) {
                log.warn("Checker de seguranca: tentativa {}/{} falhou: {}", attempt, CHECK_ATTEMPTS, ex.toString(), ex);
            }
        }
        log.warn("Checker de seguranca: esgotou {} tentativas sem resposta valida -- falha fechado (invalido)", CHECK_ATTEMPTS);
        return new CheckResult(false, List.of(), true);
    }

    private CheckResult parseCheckResult(JsonNode parsed) {
        if (parsed == null || !parsed.path("valid").isBoolean() || !parsed.path("issues").isArray()) {
            return null;
        }
        boolean valid = parsed.path("valid").asBoolean();
        List<CheckIssue> issues = new ArrayList<>();
        for (JsonNode issueNode : parsed.path("issues")) {
            Long recipeId = issueNode.path("recipeId").isNumber() ? issueNode.path("recipeId").asLong() : null;
            String reason = issueNode.path("reason").isTextual() ? issueNode.path("reason").asText() : null;
            if (recipeId == null || reason == null) {
                continue;
            }
            Integer day = issueNode.path("day").isInt() ? issueNode.path("day").asInt() : null;
            MealSlot mealSlot = issueNode.path("mealSlot").isTextual() ? parseMealSlot(issueNode.path("mealSlot").asText()) : null;
            issues.add(new CheckIssue(day, mealSlot, recipeId, reason));
        }
        return new CheckResult(valid, issues, false);
    }

    private MealSlot parseMealSlot(String value) {
        try {
            return MealSlot.valueOf(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private OpenAiChatOptions checkResponseOptions() {
        return OpenAiChatOptions.builder()
            .responseFormat(ResponseFormat.builder()
                .type(ResponseFormat.Type.JSON_SCHEMA)
                .jsonSchema(ResponseFormat.JsonSchema.builder()
                    .name("meal_safety_check")
                    .schema(CHECK_JSON_SCHEMA)
                    .strict(true)
                    .build())
                .build())
            .build();
    }

    private String systemPrompt() {
        return aiPromptService.getContent(PromptKey.MEAL_SAFETY_CHECKER_SYSTEM);
    }

    private String userPrompt(ClientProfile profile, List<MealEntryForCheck> entries) {
        StringBuilder entriesBlock = new StringBuilder();
        for (MealEntryForCheck entry : entries) {
            Recipe recipe = entry.recipe();
            entriesBlock
                .append("- dia=").append(entry.day() == null ? "null" : entry.day())
                .append("; refeicao=").append(entry.mealSlot() == null ? "null" : entry.mealSlot().name())
                .append("; recipeId=").append(recipe.id())
                .append("; nome=").append(recipe.name())
                .append("; healthTags=").append(recipe.healthTags())
                .append("; ingredientes=[").append(ingredientNames(recipe)).append("]")
                .append('\n');
        }

        return """
            Restricoes de seguranca do cliente:
            - Condicoes de saude: %s
            - Alergias: %s
            - Alimentos excluidos: %s

            Entradas a validar (cada uma e' uma refeicao do plano ou o pedido avulso):
            %s
            """.formatted(
                listOrNone(profile == null ? null : profile.healthConditions()),
                listOrNone(profile == null ? null : profile.allergies()),
                listOrNone(profile == null ? null : profile.foodExclusions()),
                entriesBlock
            );
    }

    private String ingredientNames(Recipe recipe) {
        return recipe.ingredients().stream()
            .map(line -> line.ingredient().name())
            .collect(Collectors.joining(", "));
    }

    private String listOrNone(List<String> values) {
        return values == null || values.isEmpty() ? "nenhuma" : String.join(", ", values);
    }
}

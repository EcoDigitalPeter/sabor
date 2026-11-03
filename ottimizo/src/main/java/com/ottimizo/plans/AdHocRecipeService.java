package com.ottimizo.plans;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ottimizo.catalog.Ingredient;
import com.ottimizo.catalog.IngredientCatalogService;
import com.ottimizo.catalog.MealFeedbackService;
import com.ottimizo.catalog.Recipe;
import com.ottimizo.catalog.RecipeCatalogService;
import com.ottimizo.catalog.RecipeImageService;
import com.ottimizo.catalog.RecipeIngredientRequest;
import com.ottimizo.catalog.RecipeService;
import com.ottimizo.catalog.RecipeSnapshotFactory;
import com.ottimizo.catalog.RecipeStatus;
import com.ottimizo.common.audit.AuditService;
import com.ottimizo.common.error.ErrorCode;
import com.ottimizo.common.error.ServiceException;
import com.ottimizo.common.security.CurrentUser;
import com.ottimizo.profile.ClientProfile;
import com.ottimizo.profile.ClientProfileRepository;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * BE-C08 — "Pedir receita agora" (F1-CLI, mini-wizard FE-T): pedido avulso de
 * uma unica receita fora do plano mensal, mais "guardar num dia" (substitui a
 * receita de uma entrada existente do plano activo pela receita avulsa
 * escolhida). As duas operacoes vivem no mesmo servico porque o cartao
 * BE-C08 do quadro de execucao as agrupa como uma unica funcionalidade
 * ponta-a-ponta.
 *
 * <p><b>IA + anti-alucinacao (mesmo principio de {@link AiMealPlanService}):
 * </b> reaproveita-se {@link RecipeCatalogService#eligibleForAiComposition}
 * (BE-C02, so' feedback -- NAO filtra por doenca/alergia/exclusao, essa
 * decisao passou a ser delegada ao prompt) para obter o catalogo elegivel
 * como inspiracao de estilo, mas a composicao nova e feita a partir de
 * ingredientes curados vindos de {@link IngredientCatalogService}. A IA
 * nunca inventa ingrediente nem macros: devolve linhas de ingrediente por id
 * e {@link RecipeService#createGenerated} persiste a receita real com macros
 * recalculados pelo catalogo. Se a IA falhar ou devolver ingrediente fora da
 * lista elegivel, cai-se numa receita existente do catalogo (ordenacao ja
 * prioriza "gostei", mesmo criterio deterministico usado em
 * {@link MealPlanSwapService}) em vez de falhar o pedido inteiro.
 *
 * <p><b>Checker de seguranca ({@link MealSafetyCheckerService}):</b> como o
 * catalogo elegivel deixou de estar filtrado por doenca/alergia/exclusao,
 * {@link #generateCheckedRecipe} valida SEMPRE a receita escolhida (IA ou
 * fallback deterministico) antes de {@link #ensureImage}. Se o checker
 * rejeitar uma receita composta pela IA, tenta-se UMA 2a vez, informada dos
 * problemas apontados ({@link #correctionBlock}); se a receita rejeitada
 * veio do fallback deterministico (nada a corrigir) ou a 2a tentativa ainda
 * falhar, o pedido falha com {@link ErrorCode#LSA033_ADHOC_RECIPE_UNSAFE} em
 * vez de devolver uma receita nao validada.
 *
 * <p><b>{@code mealSlot} nao filtra o catalogo elegivel enviado a IA</b>
 * (mesma decisao de ambito ja registada em {@code MealPlanSwapService} —
 * {@link Recipe} nao tem um campo equivalente a {@link MealSlot}, so
 * {@code mealTag} texto livre): a IA recebe o {@code mealTag} de cada receita
 * e o {@code mealSlot} pedido no prompt e decide com base nisso. No
 * <b>fallback deterministico</b> (IA indisponivel/invalida), no entanto,
 * prefere-se a primeira receita elegivel cujo {@code mealTag} corresponda
 * (comparacao tolerante a acentos/maiusculas/hifens) ao {@code mealSlot}
 * pedido, caindo so para a primeira elegivel sem distincao se nenhuma bater
 * certo — assim o pedido do cliente pesa mesmo quando a IA falha.
 */
@Service
public class AdHocRecipeService {

    private static final Logger log = LoggerFactory.getLogger(AdHocRecipeService.class);
    private static final int MAX_ATTEMPTS = 2;
    /** Mesmo racional de {@code AiMealPlanService.CHECKER_LOOP_MAX_ATTEMPTS}. */
    private static final int CHECKER_LOOP_MAX_ATTEMPTS = 2;

    /** Mesmo racional de {@link AiMealPlanService}: uma receita composta a partir de ingredientes curados. */
    private static final String ADHOC_RECIPE_JSON_SCHEMA = """
        {
          "type": "object",
          "properties": {
            "name": {"type": "string"},
            "description": {"type": "string"},
            "mealTag": {"type": "string"},
            "prepMinutes": {"type": "integer"},
            "ingredients": {
              "type": "array",
              "items": {
                "type": "object",
                "properties": {
                  "ingredientId": {"type": "integer"},
                  "quantity": {"type": "number"},
                  "unit": {"type": "string"}
                },
                "required": ["ingredientId", "quantity", "unit"],
                "additionalProperties": false
              }
            },
            "steps": {
              "type": "array",
              "items": {"type": "string"}
            }
          },
          "required": ["name", "description", "mealTag", "prepMinutes", "ingredients", "steps"],
          "additionalProperties": false
        }
        """;

    private final AdHocRecipeRequestRepository adHocRequests;
    private final MealPlanEntryRepository mealPlanEntries;
    private final ClientProfileRepository clientProfiles;
    private final RecipeCatalogService recipeCatalogService;
    private final IngredientCatalogService ingredientCatalogService;
    private final MealFeedbackService mealFeedbackService;
    private final RecipeService recipeService;
    private final RecipeSnapshotFactory recipeSnapshotFactory;
    private final RecipeImageService recipeImageService;
    private final AuditService audit;
    private final AiPromptService aiPromptService;
    private final MealSafetyCheckerService mealSafetyCheckerService;
    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;
    /** Auto-referencia via proxy (@Lazy self-injection) — mesmo motivo documentado em {@link AiMealPlanService}. */
    private final AdHocRecipeService self;

    @Value("${ottimizo.ai.adhoc-recipe-daily-limit:3}")
    private int dailyLimit = 3;

    public AdHocRecipeService(
        AdHocRecipeRequestRepository adHocRequests,
        MealPlanEntryRepository mealPlanEntries,
        ClientProfileRepository clientProfiles,
        RecipeCatalogService recipeCatalogService,
        IngredientCatalogService ingredientCatalogService,
        MealFeedbackService mealFeedbackService,
        RecipeService recipeService,
        RecipeSnapshotFactory recipeSnapshotFactory,
        RecipeImageService recipeImageService,
        AuditService audit,
        AiPromptService aiPromptService,
        MealSafetyCheckerService mealSafetyCheckerService,
        ChatClient.Builder chatClientBuilder,
        ObjectMapper objectMapper,
        @Lazy AdHocRecipeService self
    ) {
        this.adHocRequests = adHocRequests;
        this.mealPlanEntries = mealPlanEntries;
        this.clientProfiles = clientProfiles;
        this.recipeCatalogService = recipeCatalogService;
        this.ingredientCatalogService = ingredientCatalogService;
        this.mealFeedbackService = mealFeedbackService;
        this.recipeService = recipeService;
        this.recipeSnapshotFactory = recipeSnapshotFactory;
        this.recipeImageService = recipeImageService;
        this.audit = audit;
        this.aiPromptService = aiPromptService;
        this.mealSafetyCheckerService = mealSafetyCheckerService;
        this.chatClient = chatClientBuilder.build();
        this.objectMapper = objectMapper;
        this.self = self;
    }

    /** {@code POST /me/recipes/adhoc}. Devolve de imediato ({@code 202}); o trabalho corre em {@link #generateAsync}. */
    public AdHocRecipeHandle requestGeneration(AdHocRecipeCreateRequest request, CurrentUser actor) {
        AdHocRecipeRequest saved = self.createRequest(request, actor);
        self.generateAsync(saved.id());
        return AdHocRecipeHandle.from(saved, householdSizeFor(actor));
    }

    @Transactional
    public AdHocRecipeRequest createRequest(AdHocRecipeCreateRequest request, CurrentUser actor) {
        OffsetDateTime startOfToday = LocalDate.now().atStartOfDay().atOffset(ZoneOffset.UTC);
        long requestedToday = adHocRequests.countByUserIdAndCreatedAtGreaterThanEqual(actor.id(), startOfToday);
        if (requestedToday >= dailyLimit) {
            throw new ServiceException(ErrorCode.LSA015_ADHOC_LIMIT);
        }

        AdHocRecipeRequest saved = adHocRequests.save(
            new AdHocRecipeRequest(actor.id(), request.mealSlot(), request.goal(), request.note())
        );
        audit.record(actor, "adhoc_recipe.requested", "AdHocRecipeRequest", saved.id());
        return saved;
    }

    /** Trabalho da geracao, fora do thread do pedido. Nunca lanca — qualquer falha vira {@code FAILED}. */
    @Async
    public void generateAsync(Long requestId) {
        AdHocRecipeRequest request = adHocRequests.findById(requestId).orElse(null);
        if (request == null) {
            return;
        }
        try {
            Long userId = request.userId();
            ClientProfile profile = clientProfiles.findByUserId(userId).orElse(null);
            Set<Long> liked = mealFeedbackService.likedRecipeIds(userId);
            Set<Long> disliked = mealFeedbackService.dislikedRecipeIds(userId);
            List<Recipe> eligible = recipeCatalogService.eligibleForAiComposition(profile, liked, disliked);
            List<Ingredient> eligibleIngredients = ingredientCatalogService.eligibleFor(profile);

            if (eligible.isEmpty()) {
                throw new ServiceException(ErrorCode.LSA018_INSUFFICIENT_CATALOG);
            }

            ChosenRecipe chosen = generateCheckedRecipe(request, profile, eligible, eligibleIngredients);
            Recipe withImage = ensureImage(chosen.recipe());
            self.markReady(requestId, recipeSnapshotFactory.from(withImage));
        } catch (Exception ex) {
            log.warn("Pedido avulso {} falhou: {}", requestId, ex.toString(), ex);
            self.markFailed(requestId);
        }
    }

    /** Uma receita escolhida/composta e se veio ou nao de um caminho com IA (ver {@link #generateCheckedRecipe}). */
    private record ChosenRecipe(Recipe recipe, boolean aiDriven) {
    }

    /**
     * Chama {@link #chooseRecipe} e insiste, no maximo
     * {@link #CHECKER_LOOP_MAX_ATTEMPTS} vezes, ate' o
     * {@link MealSafetyCheckerService} validar a receita escolhida -- a 2a
     * tentativa (se chegar la') recebe os problemas apontados pela 1a via
     * {@link #correctionBlock}. Esgotadas as tentativas sem uma receita
     * valida, o pedido falha ({@link ErrorCode#LSA033_ADHOC_RECIPE_UNSAFE})
     * em vez de devolver uma receita nao validada.
     */
    private ChosenRecipe generateCheckedRecipe(
        AdHocRecipeRequest request, ClientProfile profile, List<Recipe> eligible, List<Ingredient> eligibleIngredients
    ) {
        String correctionNote = "";
        for (int attempt = 1; attempt <= CHECKER_LOOP_MAX_ATTEMPTS; attempt++) {
            ChosenRecipe chosen = chooseRecipe(request, profile, eligible, eligibleIngredients, correctionNote);
            MealSafetyCheckerService.CheckResult result = mealSafetyCheckerService.check(
                profile,
                List.of(new MealSafetyCheckerService.MealEntryForCheck(null, request.mealSlot(), chosen.recipe()))
            );
            if (result.valid()) {
                if (attempt > 1) {
                    log.info("Pedido avulso {}: checker de seguranca aceitou a receita corrigida na tentativa {}/{}",
                        request.id(), attempt, CHECKER_LOOP_MAX_ATTEMPTS);
                }
                return chosen;
            }
            log.warn("Pedido avulso {}: checker de seguranca rejeitou a receita na tentativa {}/{} ({} problema(s)): {}",
                request.id(), attempt, CHECKER_LOOP_MAX_ATTEMPTS, result.issues().size(), result.issues());
            if (!chosen.aiDriven()) {
                break;
            }
            correctionNote = correctionBlock(result);
        }
        throw new ServiceException(ErrorCode.LSA033_ADHOC_RECIPE_UNSAFE);
    }

    private String correctionBlock(MealSafetyCheckerService.CheckResult result) {
        StringBuilder builder = new StringBuilder(
            "Correcoes obrigatorias da validacao anterior (um verificador de seguranca rejeitou a receita "
                + "anterior por estes motivos -- corrige-os agora, mesmo que isso signifique compor uma "
                + "receita diferente):\n");
        for (MealSafetyCheckerService.CheckIssue issue : result.issues()) {
            builder.append("- problema=").append(issue.reason()).append('\n');
        }
        return builder.toString();
    }

    /**
     * Compoe UMA receita nova via IA (Structured Outputs), tendo em conta a
     * refeicao/objectivo/observacoes do pedido avulso. Se a IA nao responder
     * de forma valida (esgota {@link #MAX_ATTEMPTS}) ou devolver ingrediente
     * fora da paleta elegivel recebida, cai-se no fallback deterministico de
     * {@link #fallbackRecipe} — nunca se falha o pedido inteiro por causa da
     * IA.
     */
    private ChosenRecipe chooseRecipe(
        AdHocRecipeRequest request,
        ClientProfile profile,
        List<Recipe> eligible,
        List<Ingredient> eligibleIngredients,
        String correctionNote
    ) {
        Set<Long> eligibleIngredientIds = eligibleIngredients.stream()
            .map(Ingredient::id)
            .collect(Collectors.toCollection(LinkedHashSet::new));

        if (eligibleIngredientIds.isEmpty()) {
            log.warn("Pedido avulso {}: sem ingredientes elegiveis para compor, a usar fallback do catalogo", request.id());
            return new ChosenRecipe(fallbackRecipe(eligible, request.mealSlot()), false);
        }

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                String answer = chatClient.prompt()
                    .system(systemPrompt())
                    .user(userPrompt(request, profile, eligible, eligibleIngredients, correctionNote))
                    .options(adHocResponseOptions())
                    .call()
                    .content();
                JsonNode parsed = objectMapper.readTree(answer);
                GeneratedRecipeDraft draft = parseGeneratedRecipe(parsed, eligibleIngredientIds);
                if (draft != null) {
                    Recipe generated = recipeService.createGenerated(
                        request.userId(),
                        draft.name(),
                        draft.description(),
                        draft.mealTag(),
                        draft.prepMinutes(),
                        draft.ingredients(),
                        draft.steps()
                    );
                    log.info("Pedido avulso {}: IA compos recipeId={} na tentativa {}/{}",
                        request.id(), generated.id(), attempt, MAX_ATTEMPTS);
                    return new ChosenRecipe(generated, true);
                }
                log.warn("Pedido avulso {}: tentativa {}/{} devolveu composicao invalida ou ingrediente fora da paleta elegivel: {}",
                    request.id(), attempt, MAX_ATTEMPTS, answer);
            } catch (Exception ex) {
                log.warn("Pedido avulso {}: tentativa {}/{} de composicao via IA falhou: {}",
                    request.id(), attempt, MAX_ATTEMPTS, ex.toString(), ex);
            }
        }

        Recipe fallback = fallbackRecipe(eligible, request.mealSlot());
        log.warn("Pedido avulso {}: IA esgotou {} tentativas, a usar fallback deterministico -- recipeId={} "
                + "(mealSlot pedido={}, mealTag da receita escolhida={})",
            request.id(), MAX_ATTEMPTS, fallback.id(), request.mealSlot(), fallback.mealTag());
        return new ChosenRecipe(fallback, false);
    }

    private GeneratedRecipeDraft parseGeneratedRecipe(JsonNode parsed, Set<Long> eligibleIngredientIds) {
        String name = text(parsed, "name");
        String mealTag = text(parsed, "mealTag");
        JsonNode ingredientsNode = parsed == null ? null : parsed.path("ingredients");
        JsonNode stepsNode = parsed == null ? null : parsed.path("steps");
        if (isBlank(name) || isBlank(mealTag) || ingredientsNode == null || !ingredientsNode.isArray()
            || stepsNode == null || !stepsNode.isArray()) {
            return null;
        }

        List<RecipeIngredientRequest> ingredients = new ArrayList<>();
        for (JsonNode line : ingredientsNode) {
            long ingredientId = line.path("ingredientId").asLong(-1);
            BigDecimal quantity = line.path("quantity").isNumber() ? line.path("quantity").decimalValue() : null;
            String unit = text(line, "unit");
            if (ingredientId <= 0 || !eligibleIngredientIds.contains(ingredientId)
                || quantity == null || quantity.signum() <= 0 || isBlank(unit)) {
                return null;
            }
            ingredients.add(new RecipeIngredientRequest(ingredientId, quantity, unit.trim()));
        }

        List<String> steps = new ArrayList<>();
        for (JsonNode step : stepsNode) {
            if (!step.isTextual() || step.asText().isBlank()) {
                return null;
            }
            steps.add(step.asText().trim());
        }

        if (ingredients.isEmpty() || steps.isEmpty()) {
            return null;
        }
        return new GeneratedRecipeDraft(
            name.trim(),
            text(parsed, "description"),
            mealTag.trim(),
            parsed.path("prepMinutes").isInt() ? Math.max(0, parsed.path("prepMinutes").asInt()) : 0,
            ingredients,
            steps
        );
    }

    /**
     * Fallback determinístico quando a IA falha: prefere a primeira receita
     * elegível cujo {@code mealTag} corresponda ao {@code mealSlot} pedido
     * (comparação tolerante a acentos/maiúsculas/hífens/underscores — ver
     * {@link #normalizeForMealSlotMatch}), para que o pedido do cliente
     * continue a pesar mesmo sem IA. Cai para a primeira elegível sem
     * distinção se nenhuma bater certo com o {@code mealSlot}.
     */
    private Recipe fallbackRecipe(List<Recipe> eligible, MealSlot mealSlot) {
        return eligible.stream()
            .filter(recipe -> matchesMealSlot(recipe, mealSlot))
            .findFirst()
            .orElseGet(() -> eligible.get(0));
    }

    private boolean matchesMealSlot(Recipe recipe, MealSlot mealSlot) {
        if (mealSlot == null || recipe.mealTag() == null) {
            return false;
        }
        return normalizeForMealSlotMatch(recipe.mealTag()).equals(normalizeForMealSlotMatch(mealSlot.name()));
    }

    private String normalizeForMealSlotMatch(String value) {
        String withoutAccents = Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return withoutAccents.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private OpenAiChatOptions adHocResponseOptions() {
        return OpenAiChatOptions.builder()
            .responseFormat(ResponseFormat.builder()
                .type(ResponseFormat.Type.JSON_SCHEMA)
                .jsonSchema(ResponseFormat.JsonSchema.builder()
                    .name("adhoc_recipe")
                    .schema(ADHOC_RECIPE_JSON_SCHEMA)
                    .strict(true)
                    .build())
                .build())
            .build();
    }

    private String systemPrompt() {
        return aiPromptService.getContent(PromptKey.ADHOC_SYSTEM)
            .formatted(aiPromptService.getContent(PromptKey.MEAL_COMPOSITION_RULES));
    }

    private String userPrompt(
        AdHocRecipeRequest request,
        ClientProfile profile,
        List<Recipe> eligible,
        List<Ingredient> eligibleIngredients,
        String correctionNote
    ) {
        return """
            Refeicao pedida: %s.
            Objectivo do pedido: %s.
            Objectivo geral do perfil: %s.
            Observacoes do cliente: %s.
            %s
            %s
            Ingredientes elegiveis para compor (usa apenas estes ids):
            %s

            Receitas elegiveis apenas como inspiracao de estilo:
            %s
            """.formatted(
                request.mealSlot(),
                request.goal() == null ? "nao definido" : request.goal(),
                profile == null || profile.goal() == null ? "nao definido" : profile.goal(),
                request.note() == null || request.note().isBlank() ? "nenhuma" : request.note(),
                safetyProfileBlock(profile),
                correctionNote,
                ingredientPrompt(eligibleIngredients),
                recipePrompt(eligible)
            );
    }

    /**
     * Bloco de seguranca do perfil injectado no prompt -- a decisao de
     * filtrar por doenca/alergia/exclusao deixou de ser feita em Java
     * ({@link RecipeCatalogService#eligibleForAiComposition},
     * {@link IngredientCatalogService#eligibleFor}) e passa a ser delegada
     * inteiramente a IA, validada depois por {@code MealSafetyCheckerService}.
     * Mesmo bloco/racional de {@link AiMealPlanService#safetyProfileBlock}.
     */
    private String safetyProfileBlock(ClientProfile profile) {
        return """
            Restricoes de seguranca do cliente (prioridade maxima, acima de qualquer outra escolha):
            - Condicoes de saude: %s
            - Alergias: %s
            - Alimentos excluidos: %s
            - Preferencias alimentares: %s
            Nunca escolhas nem cries uma receita que contenha, entre os seus ingredientes, qualquer
            alergia/exclusao listada acima, nem que viole a condicao de saude indicada (ex.: celiaco
            -- so' receitas/ingredientes sem gluten, ve o healthTags/contemGluten recebido).
            """.formatted(
                listOrNone(profile == null ? null : profile.healthConditions()),
                listOrNone(profile == null ? null : profile.allergies()),
                listOrNone(profile == null ? null : profile.foodExclusions()),
                listOrNone(profile == null ? null : profile.dietaryPreferences())
            );
    }

    private String listOrNone(List<String> values) {
        return values == null || values.isEmpty() ? "nenhuma" : String.join(", ", values);
    }

    private String ingredientPrompt(List<Ingredient> eligibleIngredients) {
        StringBuilder builder = new StringBuilder();
        for (Ingredient ingredient : eligibleIngredients) {
            builder
                .append("- id=").append(ingredient.id())
                .append("; nome=").append(ingredient.name())
                .append("; categoria=").append(ingredient.category())
                .append("; unidadeBase=").append(ingredient.baseUnit())
                .append("; kcal100g=").append(ingredient.kcalPer100g())
                .append("; proteina100g=").append(ingredient.proteinPer100g())
                .append("; carbs100g=").append(ingredient.carbsPer100g())
                .append("; gordura100g=").append(ingredient.fatPer100g())
                .append("; fibra100g=").append(ingredient.fiberPer100g())
                .append("; contemGluten=").append(ingredient.containsGluten())
                .append('\n');
        }
        return builder.toString();
    }

    private String recipePrompt(List<Recipe> eligible) {
        StringBuilder builder = new StringBuilder();
        for (Recipe recipe : eligible) {
            builder
                .append("- id=").append(recipe.id())
                .append("; nome=").append(recipe.name())
                .append("; kcal=").append(recipe.kcal())
                .append("; tag=").append(recipe.mealTag())
                .append("; healthTags=").append(recipe.healthTags())
                .append("; ingredientes=[").append(recipeIngredientNames(recipe)).append("]")
                .append('\n');
        }
        return builder.toString();
    }

    private String recipeIngredientNames(Recipe recipe) {
        return recipe.ingredients().stream()
            .map(line -> line.ingredient().name())
            .collect(Collectors.joining(", "));
    }

    /**
     * Garante imagem para a receita realmente escolhida (pela IA ou pelo
     * fallback determinístico) — nunca uma imagem generica, best-effort:
     * se a geracao falhar, o pedido segue sem imagem em vez de falhar.
     * Mesmo padrao de {@link AiMealPlanService#ensureImagesForPlan}.
     */
    private Recipe ensureImage(Recipe recipe) {
        if (recipe.imageUrl() != null && !recipe.imageUrl().isBlank()) {
            return recipe;
        }
        try {
            return recipeImageService.ensureGenerated(recipe.id());
        } catch (Exception ex) {
            log.warn("Imagem da receita {} nao foi gerada para o pedido avulso: {}", recipe.id(), ex.toString(), ex);
            return recipe;
        }
    }

    @Transactional
    public void markReady(Long requestId, com.fasterxml.jackson.databind.JsonNode snapshot) {
        AdHocRecipeRequest fresh = adHocRequests.findById(requestId).orElse(null);
        if (fresh == null) {
            return;
        }
        fresh.markReady(snapshot);
    }

    @Transactional
    public void markFailed(Long requestId) {
        AdHocRecipeRequest fresh = adHocRequests.findById(requestId).orElse(null);
        if (fresh == null) {
            return;
        }
        fresh.markFailed();
    }

    /** {@code GET /me/recipes/adhoc/{id}} — polling do resultado (F1-CLI). */
    @Transactional(readOnly = true)
    public AdHocRecipeHandle pollStatus(Long id, CurrentUser actor) {
        AdHocRecipeRequest request = adHocRequests.findByIdAndUserId(id, actor.id())
            .orElseThrow(() -> new ServiceException(ErrorCode.LSA005_NOT_FOUND));
        return AdHocRecipeHandle.from(request, householdSizeFor(actor));
    }

    /**
     * {@code POST /me/meal-plans/entries/{id}/replace} — "guardar num dia":
     * substitui a receita de uma entrada do plano activo pela receita avulsa
     * escolhida pelo cliente. Aceita receitas {@code PUBLISHED} do catalogo
     * e receitas {@code AI_GENERATED} quando foram compostas para este mesmo
     * utilizador; qualquer outro estado/dono e tratado como {@code LSA005}.
     */
    @Transactional
    public MealPlanEntryResponse replaceEntry(Long entryId, Long recipeId, CurrentUser actor) {
        MealPlanEntry entry = mealPlanEntries.findByIdWithOwnership(entryId)
            .filter(e -> e.day().mealPlan().userId().equals(actor.id()))
            .orElseThrow(() -> new ServiceException(ErrorCode.LSA005_NOT_FOUND));

        Recipe recipe = recipeService.get(recipeId);
        if (!canUseForReplace(recipe, actor.id())) {
            throw new ServiceException(ErrorCode.LSA005_NOT_FOUND);
        }

        entry.applySwap(recipe.id(), recipeSnapshotFactory.from(recipe));
        audit.record(actor, "meal_plan_entry.replaced", "MealPlanEntry", entry.id());
        return MealPlanEntryResponse.from(entry, householdSizeFor(actor));
    }

    private boolean canUseForReplace(Recipe recipe, Long userId) {
        return recipe.status() == RecipeStatus.PUBLISHED
            || (recipe.status() == RecipeStatus.AI_GENERATED && userId.equals(recipe.generatedForUserId()));
    }

    /**
     * {@code ClientProfile.householdSize} ("pessoas em casa") do utilizador
     * autenticado -- {@code 1} quando o perfil ainda nao existe/nao tem o
     * campo definido, mesmo default de {@link ClientProfile}. Mesmo padrao
     * de {@code MealPlanService#householdSizeFor}.
     */
    private int householdSizeFor(CurrentUser actor) {
        return clientProfiles.findByUserId(actor.id())
            .map(ClientProfile::householdSize)
            .orElse(1);
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.path(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record GeneratedRecipeDraft(
        String name,
        String description,
        String mealTag,
        Integer prepMinutes,
        List<RecipeIngredientRequest> ingredients,
        List<String> steps
    ) {
    }
}

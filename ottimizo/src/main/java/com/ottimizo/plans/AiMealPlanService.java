package com.ottimizo.plans;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ottimizo.catalog.Ingredient;
import com.ottimizo.catalog.IngredientCatalogService;
import com.ottimizo.catalog.MealFeedbackService;
import com.ottimizo.catalog.Recipe;
import com.ottimizo.catalog.RecipeCatalogService;
import com.ottimizo.catalog.RecipeImageService;
import com.ottimizo.catalog.RecipeIngredientRequest;
import com.ottimizo.catalog.RecipeService;
import com.ottimizo.catalog.RecipeSnapshotFactory;
import com.ottimizo.common.audit.AuditService;
import com.ottimizo.common.error.ErrorCode;
import com.ottimizo.common.error.ServiceException;
import com.ottimizo.common.security.CurrentUser;
import com.ottimizo.profile.ClientProfile;
import com.ottimizo.profile.ClientProfileRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * BE-C03 — motor de geracao do plano mensal do cliente via Spring AI.
 *
 * <p><b>Fluxo:</b> {@link #requestGeneration} corre no thread do pedido,
 * valida perfil/limites e grava um {@link MealGeneration} em
 * {@code GENERATING} (o mesmo padrao ja usado pelo resto do dominio Cliente:
 * {@code MealPlanSwapService}, {@code RecipeCatalogService}). Devolve de
 * imediato ({@code 202 Accepted}, ver {@link MealPlanController}); o trabalho
 * pesado (chamada a IA + persistencia do plano) corre depois, em segundo
 * plano, em {@link #generateAsync}.
 *
 * <p><b>Anti-alucinacao (mesmo principio de {@code StoreRankingService}):</b>
 * a IA nunca ve o catalogo inteiro nem inventa ingredientes/macros. Primeiro
 * tenta compor um pool semanal pequeno combinando receitas ja registadas
 * pelo admin (reaproveitadas por {@code recipeId}, ver {@link PoolItem}) com
 * receitas novas usando ids de ingredientes vindos de
 * {@link IngredientCatalogService}; as receitas novas sao gravadas como
 * {@code AI_GENERATED} e so depois, junto com as reaproveitadas, distribuidas
 * pelo plano. Se a composicao falhar, cai-se para o comportamento de
 * seguranca: receitas {@code PUBLISHED} elegiveis via
 * {@link RecipeCatalogService#eligibleForAiComposition} (NAO filtradas por
 * doenca/alergia/exclusao -- essa decisao passou a ser delegada ao prompt,
 * ver {@link MealSafetyCheckerService}).
 *
 * <p><b>Tres niveis de composicao, envolvidos por {@link #generateCandidate}
 * ({@link ErrorCode#LSA018_INSUFFICIENT_CATALOG} so' se o catalogo do admin
 * estiver vazio antes de sequer tentar):</b>
 * <ol>
 *   <li>{@link #requestWeeklyPoolFromAi} tenta compor o pool semanal novo
 *       (ate {@link #MAX_ATTEMPTS} tentativas). Falhar aqui NAO lanca
 *       excepcao — devolve pool vazio.</li>
 *   <li>Pool vazio faz {@link #generateCandidate} tentar a via antiga: IA
 *       escolhe {@code recipeId} do catalogo elegivel (tambem ate
 *       {@link #MAX_ATTEMPTS} tentativas, {@link #requestAssignmentFromAi}).
 *       Esgotar as tentativas lanca {@link ErrorCode#LSA013_AI_UNAVAILABLE},
 *       apanhado por {@link #generateCandidate} para seguir para o nivel
 *       seguinte em vez de propagar.</li>
 *   <li>Esgotados os dois niveis de IA, distribuicao puramente
 *       deterministica sobre o catalogo elegivel (rotacao por {@code mealTag},
 *       {@link #normalizeAssignment} chamado com um plano vazio) — mesmo
 *       mecanismo que ja preenche slots individuais alucinados, aqui aplicado
 *       ao plano inteiro. So' aqui {@code aiDriven=false}.</li>
 * </ol>
 * Nota a parte: se a resposta da via antiga (nivel 2) e estruturalmente
 * valida mas contem um {@code recipeId} individual invalido/alucinado para um
 * dia+refeicao, NAO se repete a chamada inteira — esse slot e apenas
 * preenchido por {@link #normalizeAssignment} com uma receita elegivel real
 * (mesma logica de rotacao do nivel 3, so que so' para esse slot).
 *
 * <p><b>Checker de seguranca ({@link MealSafetyCheckerService}):</b> desde
 * que {@link RecipeCatalogService#eligibleForAiComposition}/
 * {@link IngredientCatalogService#eligibleFor} deixaram de filtrar por
 * doenca/alergia/exclusao (essa decisao passou a ser delegada ao prompt),
 * {@link #generateCheckedCandidate} valida cada candidato com uma 2a IA antes
 * de {@link #persistPlan}/{@link #appendWeek}. Se o checker rejeitar e o
 * candidato ainda for corrigivel (veio de um caminho com IA), gera-se UMA 2a
 * vez, informada dos problemas apontados ({@link #correctionBlock}). Se
 * mesmo assim invalido (ou se ja nao havia IA nenhuma a corrigir), a geracao
 * falha com {@link ErrorCode#LSA032_MEAL_PLAN_UNSAFE} em vez de persistir um
 * plano nao validado.
 *
 * <p><b>Decisao de scope (sem formula de meta calorica no plano funcional):</b>
 * {@code targetKcal} de cada dia usa o proprio total do dia gerado como
 * referencia (nao ha uma formula de meta calorica por objectivo/perfil
 * documentada em {@code docs/plano/01-functional-plan.md}) — inventar uma
 * formula de nutricao aqui seria uma decisao fora do ambito deste cartao.
 */
@Service
public class AiMealPlanService {

    private static final Logger log = LoggerFactory.getLogger(AiMealPlanService.class);

    private static final int MAX_ATTEMPTS = 2;
    /**
     * Numero maximo de candidatos gerados por semana/lote ate' o
     * {@link MealSafetyCheckerService} aceitar um -- a 2a tentativa (se
     * chegar la') e' informada dos problemas apontados pelo checker na 1a
     * (ver {@link #correctionBlock}). Se mesmo assim nenhum candidato passar,
     * a geracao falha ({@link ErrorCode#LSA032_MEAL_PLAN_UNSAFE}) em vez de
     * persistir um plano nao validado -- com o filtro duro de doenca/alergia
     * removido de {@link RecipeCatalogService#eligibleForAiComposition}/
     * {@link IngredientCatalogService#eligibleFor}, o checker passa a ser a
     * unica rede de seguranca deste fluxo.
     */
    private static final int CHECKER_LOOP_MAX_ATTEMPTS = 2;
    /**
     * Igual a WEEK_SIZE (7) -- com um valor menor, o cursor round-robin de
     * normalizeAssignment repete a mesma receita a cada N dias dentro da
     * semana (ex.: N=3 fazia o dia 1/4/7 saírem identicos). Sobe o custo da
     * chamada a IA (mais receitas pedidas por slot), mas evita repeticao
     * visivel dentro da mesma semana.
     */
    private static final int MAX_RECIPES_PER_MEAL_TAG = 7;
    /**
     * O plano deixou de ser gerado de uma vez so' (mes inteiro, ~30 dias
     * numa unica chamada a IA) por custo -- passa a ser gerado por semanas,
     * a seguinte so' quando a anterior estiver toda completada (ver
     * {@link #maybeGenerateNextWeek}, {@link MealPlan#daysGenerated}, V010).
     */
    private static final int WEEK_SIZE = 7;
    // Ordem tem de coincidir com a do enum MealSlot (pequeno-almoco/almoco/jantar
    // sao as 3 refeicoes principais; lanche e' o 4o slot opcional) -- slotsFor()
    // abaixo faz subList(0, mealsPerDay), por isso com esta lista trocada um
    // perfil de 3 refeicoes/dia recebia pequeno-almoco+almoco+lanche e nunca
    // jantar (bug relatado 2026-09-09).
    private static final List<MealSlot> ALL_SLOTS =
        List.of(MealSlot.PEQUENO_ALMOCO, MealSlot.ALMOCO, MealSlot.JANTAR, MealSlot.LANCHE);
    private static final Locale PT = Locale.forLanguageTag("pt-PT");

    /**
     * Forma exigida a resposta da IA via OpenAI Structured Outputs
     * ({@code response_format: json_schema}) — a API garante esta forma
     * antes de a resposta chegar aqui, o que elimina a classe de falhas
     * "JSON estruturalmente invalido" que antes so era apanhada (e
     * descartada sem log) no {@code catch} de {@link #requestAssignmentFromAi}.
     * Tem de reflectir exactamente o formato pedido em {@link #systemPrompt()}
     * e assumido por {@link #normalizeAssignment}.
     */
    private static final String MEAL_PLAN_JSON_SCHEMA = """
        {
          "type": "object",
          "properties": {
            "days": {
              "type": "array",
              "items": {
                "type": "object",
                "properties": {
                  "day": {"type": "integer"},
                  "meals": {
                    "type": "array",
                    "items": {
                      "type": "object",
                      "properties": {
                        "mealSlot": {"type": "string"},
                        "recipeId": {"type": "integer"}
                      },
                      "required": ["mealSlot", "recipeId"],
                      "additionalProperties": false
                    }
                  }
                },
                "required": ["day", "meals"],
                "additionalProperties": false
              }
            }
          },
          "required": ["days"],
          "additionalProperties": false
        }
        """;

    private static final String WEEKLY_RECIPE_POOL_JSON_SCHEMA = """
        {
          "type": "object",
          "properties": {
            "recipes": {
              "type": "array",
              "items": {
                "type": "object",
                "properties": {
                  "recipeId": {"type": ["integer", "null"]},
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
                "required": ["recipeId", "name", "description", "mealTag", "prepMinutes", "ingredients", "steps"],
                "additionalProperties": false
              }
            }
          },
          "required": ["recipes"],
          "additionalProperties": false
        }
        """;

    private final MealGenerationRepository mealGenerations;
    private final MealPlanRepository mealPlans;
    private final MealPlanDayRepository mealPlanDays;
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
    /**
     * Auto-referencia via proxy (padrao {@code @Lazy self-injection}):
     * necessaria porque {@link #generateAsync} ({@code @Async}) e
     * {@link #createGeneration}/{@link #persistPlan} ({@code @Transactional})
     * tem de ser invocados atraves do proxy do Spring para essas anotacoes
     * terem efeito — uma chamada directa a {@code this.metodo(...)} dentro da
     * propria classe ignora ambos os proxies (AOP self-invocation).
     */
    private final AiMealPlanService self;

    @Value("${ottimizo.ai.meal-plan-daily-limit:3}")
    private int dailyLimit = 3;

    public AiMealPlanService(
        MealGenerationRepository mealGenerations,
        MealPlanRepository mealPlans,
        MealPlanDayRepository mealPlanDays,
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
        @Lazy AiMealPlanService self
    ) {
        this.mealGenerations = mealGenerations;
        this.mealPlans = mealPlans;
        this.mealPlanDays = mealPlanDays;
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

    /**
     * {@code POST /me/meal-plans} (F1-CLI-02). Corre no thread do pedido: so
     * faz as validacoes rapidas (perfil completo, sem geracao em curso,
     * limite diario) e grava o {@link MealGeneration} — a chamada a IA em si
     * so arranca depois deste metodo devolver (ver {@link #createGeneration}
     * para o porque de nao arrancar o {@code @Async} dentro da mesma
     * transaccao).
     */
    public MealGenerationResponse requestGeneration(CurrentUser actor) {
        MealGeneration generation = self.createGeneration(actor);
        self.generateAsync(generation.id());
        return MealGenerationResponse.from(generation);
    }

    /**
     * Valida + grava a geracao numa transaccao curta e propria. Tem de
     * terminar (e portanto fazer commit) ANTES de {@link #generateAsync} ser
     * chamado — se disparassemos o {@code @Async} ainda dentro desta
     * transaccao, o thread em segundo plano podia tentar ler a geracao antes
     * do commit e nao a encontrar.
     */
    @Transactional
    public MealGeneration createGeneration(CurrentUser actor) {
        ClientProfile profile = clientProfiles.findByUserId(actor.id()).orElse(null);
        ensureProfileComplete(profile);

        if (mealGenerations.existsByUserIdAndKindAndStatus(
            actor.id(), MealGenerationKind.MONTHLY_PLAN, MealGenerationStatus.GENERATING)) {
            throw new ServiceException(ErrorCode.LSA011_GENERATION_IN_PROGRESS);
        }

        OffsetDateTime startOfToday = LocalDate.now().atStartOfDay().atOffset(ZoneOffset.UTC);
        long generatedToday = mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(
            actor.id(), MealGenerationKind.MONTHLY_PLAN, startOfToday);
        if (generatedToday >= dailyLimit) {
            throw new ServiceException(ErrorCode.LSA012_GENERATION_LIMIT);
        }

        // O existsByUserIdAndKindAndStatus acima nao e' atomico (TOCTOU): dois
        // pedidos concorrentes do mesmo utilizador podem passar ambos antes de
        // qualquer um committar. ux_meal_generations_one_in_progress (V011,
        // indice unico parcial) e' quem realmente impede o duplicado -- se o
        // insert seguinte violar esse indice, e' exactamente essa corrida.
        MealGeneration generation;
        try {
            generation = mealGenerations.save(new MealGeneration(actor.id(), MealGenerationKind.MONTHLY_PLAN));
        } catch (DataIntegrityViolationException ex) {
            throw new ServiceException(ErrorCode.LSA011_GENERATION_IN_PROGRESS);
        }
        audit.record(actor, "meal_plan.generation.requested", "MealGeneration", generation.id());
        return generation;
    }

    /**
     * Trabalho pesado da geracao (chamada a IA + persistencia do plano),
     * fora do thread do pedido. Nunca lanca — qualquer falha e capturada e
     * traduzida num {@link MealGeneration#markFailed}, nunca propagada (nao
     * ha ninguem a "apanhar" a excepcao de um metodo {@code @Async void}).
     */
    @Async
    public void generateAsync(Long generationId) {
        MealGeneration generation = mealGenerations.findById(generationId).orElse(null);
        if (generation == null) {
            return;
        }
        Long userId = generation.userId();
        try {
            ClientProfile profile = clientProfiles.findByUserId(userId).orElse(null);
            Set<Long> liked = mealFeedbackService.likedRecipeIds(userId);
            Set<Long> disliked = mealFeedbackService.dislikedRecipeIds(userId);
            List<Recipe> eligible = recipeCatalogService.eligibleForAiComposition(profile, liked, disliked);
            List<Ingredient> eligibleIngredients = ingredientCatalogService.eligibleFor(profile);

            if (eligible.isEmpty()) {
                throw new ServiceException(ErrorCode.LSA018_INSUFFICIENT_CATALOG);
            }

            List<MealSlot> slots = slotsFor(profile);
            LocalDate monthStart = YearMonth.now().atDay(1);
            int monthLength = YearMonth.now().lengthOfMonth();
            int days = Math.min(WEEK_SIZE, monthLength);

            GeneratedPlanCandidate candidate = generateCheckedCandidate(userId, profile, eligible, eligibleIngredients, slots, days);

            Map<Long, Recipe> eligibleById = candidate.recipesForPlan().stream()
                .collect(Collectors.toMap(Recipe::id, r -> r, (a, b) -> a, LinkedHashMap::new));

            Long planId = self.persistPlan(userId, buildProfileSnapshot(profile), monthStart, days, slots, candidate.assignment(), eligibleById);

            self.markReady(generationId, planId, userId);
        } catch (Exception ex) {
            log.warn("Geracao {} do plano do utilizador {} falhou: {}", generationId, userId, ex.toString(), ex);
            self.markFailed(generationId, userId, ex);
        }
    }

    @Transactional
    public void markReady(Long generationId, Long planId, Long userId) {
        MealGeneration fresh = mealGenerations.findById(generationId).orElseThrow();
        fresh.markReady(planId);
        mealGenerations.save(fresh);
        audit.record(userId, "meal_plan.generation.ready", "MealPlan", planId, Map.of("generationId", generationId));
    }

    @Transactional
    public void markFailed(Long generationId, Long userId, Exception ex) {
        ErrorCode code = ex instanceof ServiceException se ? se.code() : ErrorCode.LSA013_AI_UNAVAILABLE;
        MealGeneration fresh = mealGenerations.findById(generationId).orElse(null);
        if (fresh == null) {
            return;
        }
        fresh.markFailed(code.name());
        mealGenerations.save(fresh);
        audit.record(userId, "meal_plan.generation.failed", "MealGeneration", generationId, Map.of("errorCode", code.name()));
    }

    /**
     * Chamado por {@link MealPlanController} depois de {@code PATCH
     * .../entries/{id}/completed} confirmar {@code completed=true} (fora da
     * transaccao desse pedido, ja commitada -- ver {@link #generateNextWeekAsync}
     * para o porque disto importar). Verifica se a semana ficou toda
     * completada e, se sim, dispara a geracao da seguinte.
     */
    public void notifyEntryCompleted(Long entryId, boolean completed) {
        if (!completed) {
            return;
        }
        MealPlanEntry entry = mealPlanEntries.findByIdWithOwnership(entryId).orElse(null);
        if (entry == null) {
            return;
        }
        maybeGenerateNextWeek(entry.day().mealPlan().id());
    }

    /**
     * So' avanca se TODAS as entradas actualmente persistidas do plano
     * estiverem completadas -- como as semanas anteriores so' desbloqueiam
     * a seguinte depois de completadas por inducao, isto equivale a "a
     * ultima semana gerada esta completa", sem precisar de guardar
     * explicitamente os limites de cada semana.
     */
    private void maybeGenerateNextWeek(Long planId) {
        List<MealPlanDay> days = mealPlanDays.findByMealPlan_IdOrderByDateAsc(planId);
        if (days.isEmpty()) {
            return;
        }
        List<Long> dayIds = days.stream().map(MealPlanDay::id).toList();
        List<MealPlanEntry> entries = mealPlanEntries.findByDay_IdInOrderByIdAsc(dayIds);
        if (entries.isEmpty() || !entries.stream().allMatch(MealPlanEntry::completed)) {
            return;
        }

        MealPlan plan = mealPlans.findById(planId).orElse(null);
        if (plan == null || plan.status() != MealPlanStatus.ACTIVE) {
            return;
        }
        int monthLength = YearMonth.from(plan.monthStart()).lengthOfMonth();
        if (plan.daysGenerated() >= monthLength) {
            return;
        }

        MealGeneration generation = self.createContinuationGeneration(plan.userId());
        if (generation == null) {
            return;
        }
        self.generateNextWeekAsync(generation.id());
    }

    /**
     * Mesmo guard de corrida ja usado em {@link #createGeneration}
     * (existsByUserIdAndKindAndStatus) -- evita duas semanas seguintes
     * geradas em duplicado se duas entradas da mesma semana forem marcadas
     * completas quase ao mesmo tempo (dois pedidos concorrentes).
     * {@code null} sinaliza "ja ha uma geracao em curso, nao repetir".
     */
    @Transactional
    public MealGeneration createContinuationGeneration(Long userId) {
        if (mealGenerations.existsByUserIdAndKindAndStatus(
            userId, MealGenerationKind.MONTHLY_PLAN, MealGenerationStatus.GENERATING)) {
            return null;
        }
        // Mesma corrida documentada em createGeneration -- aqui pode acontecer
        // se duas entradas da mesma semana forem marcadas "Comi isto" quase ao
        // mesmo tempo. ux_meal_generations_one_in_progress (V011) e' o
        // guard real; null tem o mesmo significado que o caminho acima
        // (ja ha uma geracao em curso, nao repetir).
        try {
            return mealGenerations.save(new MealGeneration(userId, MealGenerationKind.MONTHLY_PLAN));
        } catch (DataIntegrityViolationException ex) {
            return null;
        }
    }

    /**
     * Continuacao assincrona da geracao (BE-C03, revisao Free/custo): gera
     * so' a semana seguinte (ou o resto do mes, se for menor) do plano
     * ACTIVE do utilizador. Chamado a partir de {@link #maybeGenerateNextWeek}
     * (via {@link #self}, nunca directamente dentro da mesma transaccao que
     * cria a {@link MealGeneration} -- mesmo motivo ja documentado em
     * {@link #requestGeneration}: o thread @Async podia nao ver a geracao
     * ainda por commitar).
     */
    @Async
    public void generateNextWeekAsync(Long generationId) {
        MealGeneration generation = mealGenerations.findById(generationId).orElse(null);
        if (generation == null) {
            return;
        }
        Long userId = generation.userId();
        try {
            MealPlan plan = mealPlans.findByUserIdAndStatus(userId, MealPlanStatus.ACTIVE).orElse(null);
            if (plan == null) {
                throw new ServiceException(ErrorCode.LSA005_NOT_FOUND);
            }
            int monthLength = YearMonth.from(plan.monthStart()).lengthOfMonth();
            int remaining = monthLength - plan.daysGenerated();
            if (remaining <= 0) {
                self.markReady(generationId, plan.id(), userId);
                return;
            }
            int batchSize = Math.min(WEEK_SIZE, remaining);

            ClientProfile profile = clientProfiles.findByUserId(userId).orElse(null);
            Set<Long> liked = mealFeedbackService.likedRecipeIds(userId);
            Set<Long> disliked = mealFeedbackService.dislikedRecipeIds(userId);
            List<Recipe> eligible = recipeCatalogService.eligibleForAiComposition(profile, liked, disliked);
            List<Ingredient> eligibleIngredients = ingredientCatalogService.eligibleFor(profile);
            if (eligible.isEmpty()) {
                throw new ServiceException(ErrorCode.LSA018_INSUFFICIENT_CATALOG);
            }

            List<MealSlot> slots = slotsFor(profile);
            GeneratedPlanCandidate candidate = generateCheckedCandidate(userId, profile, eligible, eligibleIngredients, slots, batchSize);
            Map<Long, Recipe> eligibleById = candidate.recipesForPlan().stream()
                .collect(Collectors.toMap(Recipe::id, r -> r, (a, b) -> a, LinkedHashMap::new));

            self.appendWeek(plan.id(), plan.daysGenerated(), batchSize, slots, candidate.assignment(), eligibleById);
            self.markReady(generationId, plan.id(), userId);
        } catch (Exception ex) {
            log.warn("Continuacao do plano do utilizador {} falhou: {}", userId, ex.toString(), ex);
            self.markFailed(generationId, userId, ex);
        }
    }

    /**
     * Persiste o plano mensal (arquiva o plano {@code ACTIVE} anterior do
     * utilizador, se existir, cria o novo {@code MealPlan}/dias/entradas).
     * Chamado atraves de {@link #self} a partir de {@link #generateAsync}
     * (que corre num thread {@code @Async}, sem transaccao propria) para que
     * toda a escrita aconteca numa unica transaccao.
     */
    @Transactional
    public Long persistPlan(
        Long userId,
        JsonNode profileSnapshot,
        LocalDate monthStart,
        int days,
        List<MealSlot> slots,
        Map<Integer, Map<MealSlot, Long>> assignment,
        Map<Long, Recipe> eligibleById
    ) {
        // saveAndFlush (nao so' save) e' proposital: o Hibernate manda sempre
        // INSERTs antes de UPDATEs na mesma flush, seja qual for a ordem do
        // codigo -- sem forcar este UPDATE agora, o INSERT do plano novo
        // (2 linhas mais abaixo) seria enviado primeiro, com as duas linhas
        // ACTIVE ao mesmo tempo, rebentando ux_meal_plans_one_active. Real em
        // producao, nao so' um caso raro de concorrencia.
        mealPlans.findByUserIdAndStatus(userId, MealPlanStatus.ACTIVE).ifPresent(existing -> {
            existing.archive();
            mealPlans.saveAndFlush(existing);
        });

        MealPlan plan = mealPlans.save(new MealPlan(userId, monthStart, profileSnapshot));
        Map<Long, Recipe> recipesWithImages = ensureImagesForPlan(assignment, eligibleById);
        persistDays(plan, 0, days, slots, assignment, recipesWithImages);
        plan.extendDaysGenerated(days);

        return plan.id();
    }

    /**
     * Acrescenta mais uma semana (ou o resto do mes, se for menor que
     * {@link #WEEK_SIZE}) a um plano ja existente -- nunca arquiva nem cria
     * um {@link MealPlan} novo, so' os {@link MealPlanDay}/{@link MealPlanEntry}
     * seguintes. Chamado por {@link #generateNextWeekAsync}.
     */
    @Transactional
    public void appendWeek(
        Long planId,
        int dayOffset,
        int days,
        List<MealSlot> slots,
        Map<Integer, Map<MealSlot, Long>> assignment,
        Map<Long, Recipe> eligibleById
    ) {
        MealPlan plan = mealPlans.findById(planId)
            .orElseThrow(() -> new ServiceException(ErrorCode.LSA005_NOT_FOUND));
        Map<Long, Recipe> recipesWithImages = ensureImagesForPlan(assignment, eligibleById);
        persistDays(plan, dayOffset, days, slots, assignment, recipesWithImages);
        plan.extendDaysGenerated(days);
    }

    /**
     * Persiste {@code days} dias a partir de {@code dayOffset} (numero
     * absoluto de dias do mes ja gerados antes desta chamada -- 0 na
     * primeira geracao). {@code assignment}/{@code slots} sao sempre
     * indexados de forma relativa (1..days), independente do offset.
     */
    private void persistDays(
        MealPlan plan,
        int dayOffset,
        int days,
        List<MealSlot> slots,
        Map<Integer, Map<MealSlot, Long>> assignment,
        Map<Long, Recipe> recipesWithImages
    ) {
        for (int relativeDay = 1; relativeDay <= days; relativeDay++) {
            int absoluteDayNumber = dayOffset + relativeDay;
            LocalDate date = plan.monthStart().plusDays(absoluteDayNumber - 1L);
            Map<MealSlot, Long> daySlots = assignment.getOrDefault(relativeDay, Map.of());

            List<Recipe> dayRecipes = daySlots.values().stream()
                .map(recipesWithImages::get)
                .filter(Objects::nonNull)
                .toList();

            DayMacros macros = aggregateDay(dayRecipes);

            MealPlanDay day = mealPlanDays.save(new MealPlanDay(
                plan,
                date,
                weekdayLabel(date),
                macros.totalKcal(),
                macros.totalKcal(),
                macros.proteinPct(),
                macros.carbsPct(),
                macros.fatPct(),
                macros.fiberPct()
            ));

            for (MealSlot slot : slots) {
                Long recipeId = daySlots.get(slot);
                Recipe recipe = recipeId == null ? null : recipesWithImages.get(recipeId);
                if (recipe == null) {
                    continue;
                }
                JsonNode snapshot = recipeSnapshotFactory.from(recipe);
                mealPlanEntries.save(new MealPlanEntry(day, slot, recipe.id(), snapshot));
            }
        }
    }

    private Map<Long, Recipe> ensureImagesForPlan(
        Map<Integer, Map<MealSlot, Long>> assignment,
        Map<Long, Recipe> eligibleById
    ) {
        Map<Long, Recipe> result = new LinkedHashMap<>(eligibleById);
        Set<Long> usedRecipeIds = assignment.values().stream()
            .flatMap(daySlots -> daySlots.values().stream())
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(LinkedHashSet::new));

        for (Long recipeId : usedRecipeIds) {
            Recipe recipe = eligibleById.get(recipeId);
            if (recipe == null || (recipe.imageUrl() != null && !recipe.imageUrl().isBlank())) {
                continue;
            }
            try {
                Recipe withImage = recipeImageService.ensureGenerated(recipeId);
                if (withImage != null) {
                    result.put(recipeId, withImage);
                    log.info("Imagem da receita {} gerada com sucesso durante o plano: {}", recipeId, withImage.imageUrl());
                }
            } catch (Exception ex) {
                log.warn("Imagem da receita {} nao foi gerada durante o plano: {}", recipeId, ex.toString(), ex);
            }
        }

        return result;
    }

    // ---- IA -------------------------------------------------------------

    /**
     * Um candidato de plano ja' composto (receitas + atribuicao dia/refeicao),
     * ainda por validar pelo {@link MealSafetyCheckerService}.
     * {@code aiDriven=false} so' quando {@code assignment} veio inteiramente
     * do nivel 3 (rotacao deterministica, sem IA nenhuma) -- nesse caso nao
     * ha nada para a IA corrigir, por isso {@link #generateCheckedCandidate}
     * nao insiste numa 2a tentativa.
     */
    private record GeneratedPlanCandidate(
        List<Recipe> recipesForPlan,
        Map<Integer, Map<MealSlot, Long>> assignment,
        boolean aiDriven
    ) {
    }

    /**
     * Gera um candidato e insiste, no maximo {@link #CHECKER_LOOP_MAX_ATTEMPTS}
     * vezes, ate' o {@link MealSafetyCheckerService} o validar -- a 2a
     * tentativa (se chegar la') recebe os problemas apontados pela 1a via
     * {@link #correctionBlock}. Esgotadas as tentativas sem um candidato
     * valido, a geracao falha ({@link ErrorCode#LSA032_MEAL_PLAN_UNSAFE}) em
     * vez de persistir um plano nao validado.
     */
    private GeneratedPlanCandidate generateCheckedCandidate(
        Long userId, ClientProfile profile, List<Recipe> eligible, List<Ingredient> eligibleIngredients,
        List<MealSlot> slots, int days
    ) {
        String correctionNote = "";
        for (int attempt = 1; attempt <= CHECKER_LOOP_MAX_ATTEMPTS; attempt++) {
            GeneratedPlanCandidate candidate = generateCandidate(userId, profile, eligible, eligibleIngredients, slots, days, correctionNote);
            MealSafetyCheckerService.CheckResult result =
                mealSafetyCheckerService.check(profile, toCheckEntries(candidate, days, slots));
            if (result.valid()) {
                if (attempt > 1) {
                    log.info("Geracao de plano: checker de seguranca aceitou o candidato corrigido na tentativa {}/{}",
                        attempt, CHECKER_LOOP_MAX_ATTEMPTS);
                }
                return candidate;
            }
            log.warn("Geracao de plano: checker de seguranca rejeitou o candidato na tentativa {}/{} ({} problema(s)): {}",
                attempt, CHECKER_LOOP_MAX_ATTEMPTS, result.issues().size(), result.issues());
            if (!candidate.aiDriven()) {
                break;
            }
            correctionNote = correctionBlock(result);
        }
        throw new ServiceException(ErrorCode.LSA032_MEAL_PLAN_UNSAFE);
    }

    /**
     * Compoe um candidato: tenta primeiro o pool semanal
     * ({@link #requestWeeklyPoolFromAi}); se vazio, tenta a via antiga
     * ({@link #requestAssignmentFromAi}); se essa tambem falhar
     * ({@link ErrorCode#LSA013_AI_UNAVAILABLE}), cai na distribuicao
     * puramente deterministica ({@link #normalizeAssignment} com plano
     * vazio) -- o unico caso em que {@code aiDriven=false}.
     */
    private GeneratedPlanCandidate generateCandidate(
        Long userId, ClientProfile profile, List<Recipe> eligible, List<Ingredient> eligibleIngredients,
        List<MealSlot> slots, int days, String correctionNote
    ) {
        List<Recipe> pool = requestWeeklyPoolFromAi(userId, profile, eligible, eligibleIngredients, slots, days, correctionNote);
        if (!pool.isEmpty()) {
            Set<Long> recipeIds = pool.stream().map(Recipe::id).collect(Collectors.toCollection(LinkedHashSet::new));
            Map<Integer, Map<MealSlot, Long>> assignment = normalizeAssignment(emptyAiPlan(), recipeIds, pool, days, slots);
            return new GeneratedPlanCandidate(pool, assignment, true);
        }

        try {
            Map<Integer, Map<MealSlot, Long>> assignment = requestAssignmentFromAi(profile, eligible, days, slots, correctionNote);
            return new GeneratedPlanCandidate(eligible, assignment, true);
        } catch (ServiceException ex) {
            if (ex.code() != ErrorCode.LSA013_AI_UNAVAILABLE) {
                throw ex;
            }
            log.warn("Geracao de plano: IA tambem falhou na escolha por catalogo, a distribuir fallback deterministico");
            Set<Long> eligibleIds = eligible.stream().map(Recipe::id).collect(Collectors.toCollection(LinkedHashSet::new));
            Map<Integer, Map<MealSlot, Long>> assignment = normalizeAssignment(emptyAiPlan(), eligibleIds, eligible, days, slots);
            return new GeneratedPlanCandidate(eligible, assignment, false);
        }
    }

    private List<MealSafetyCheckerService.MealEntryForCheck> toCheckEntries(
        GeneratedPlanCandidate candidate, int days, List<MealSlot> slots
    ) {
        Map<Long, Recipe> byId = candidate.recipesForPlan().stream()
            .collect(Collectors.toMap(Recipe::id, r -> r, (a, b) -> a, LinkedHashMap::new));
        List<MealSafetyCheckerService.MealEntryForCheck> entries = new ArrayList<>();
        for (int day = 1; day <= days; day++) {
            Map<MealSlot, Long> daySlots = candidate.assignment().getOrDefault(day, Map.of());
            for (MealSlot slot : slots) {
                Long recipeId = daySlots.get(slot);
                Recipe recipe = recipeId == null ? null : byId.get(recipeId);
                if (recipe != null) {
                    entries.add(new MealSafetyCheckerService.MealEntryForCheck(day, slot, recipe));
                }
            }
        }
        return entries;
    }

    private String correctionBlock(MealSafetyCheckerService.CheckResult result) {
        StringBuilder builder = new StringBuilder(
            "Correcoes obrigatorias da validacao anterior (um verificador de seguranca rejeitou o plano "
                + "anterior por estes motivos -- corrige-os agora, mesmo que isso signifique escolher "
                + "receitas diferentes):\n");
        for (MealSafetyCheckerService.CheckIssue issue : result.issues()) {
            builder
                .append("- recipeId=").append(issue.recipeId())
                .append(issue.day() == null ? "" : "; dia=" + issue.day())
                .append(issue.mealSlot() == null ? "" : "; refeicao=" + issue.mealSlot())
                .append("; problema=").append(issue.reason())
                .append('\n');
        }
        return builder.toString();
    }

    /**
     * Minimo de receitas distintas pedidas por mealTag no pool semanal --
     * limitado a MAX_RECIPES_PER_MEAL_TAG para nao disparar o custo da
     * chamada a IA mesmo numa semana completa de 7 dias.
     */
    private int minRecipesPerTag(int days) {
        return Math.min(days, MAX_RECIPES_PER_MEAL_TAG);
    }

    private List<Recipe> requestWeeklyPoolFromAi(
        Long userId,
        ClientProfile profile,
        List<Recipe> styleReferences,
        List<Ingredient> eligibleIngredients,
        List<MealSlot> slots,
        int days,
        String correctionNote
    ) {
        Set<Long> eligibleIngredientIds = eligibleIngredients.stream()
            .map(Ingredient::id)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (eligibleIngredientIds.isEmpty()) {
            log.warn("Geracao de plano: sem ingredientes elegiveis para compor pool semanal, a usar catalogo publicado");
            return List.of();
        }

        Map<Long, Recipe> eligibleRecipeById = styleReferences.stream()
            .collect(Collectors.toMap(Recipe::id, r -> r, (a, b) -> a, LinkedHashMap::new));

        int minPerTag = minRecipesPerTag(days);
        List<PoolItem> bestItems = List.of();
        int bestScore = -1;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                String answer = chatClient.prompt()
                    .system(weeklyPoolSystemPrompt(minPerTag, slots.size()))
                    .user(weeklyPoolUserPrompt(profile, styleReferences, eligibleIngredients, slots, correctionNote))
                    .options(weeklyPoolResponseOptions())
                    .call()
                    .content();
                JsonNode parsed = objectMapper.readTree(answer);
                List<PoolItem> items = parseGeneratedPool(parsed, eligibleIngredientIds, eligibleRecipeById);
                int score = varietyScore(items, slots, minPerTag);
                if (score > bestScore) {
                    bestScore = score;
                    bestItems = items;
                }
                if (!items.isEmpty() && hasSufficientVariety(items, slots, minPerTag)) {
                    log.info("Geracao de plano: IA compos pool semanal com variedade suficiente ({} receitas) na tentativa {}/{}",
                        items.size(), attempt, MAX_ATTEMPTS);
                    return persistPoolItems(userId, items, eligibleRecipeById);
                }
                log.warn("Geracao de plano: tentativa {}/{} devolveu pool sem variedade minima ({} por refeicao): {}",
                    attempt, MAX_ATTEMPTS, minPerTag, answer);
            } catch (Exception ex) {
                log.warn("Geracao de plano: tentativa {}/{} de composicao do pool semanal falhou: {}",
                    attempt, MAX_ATTEMPTS, ex.toString(), ex);
            }
        }

        if (!bestItems.isEmpty()) {
            try {
                log.warn("Geracao de plano: pool semanal nao atingiu variedade minima ({} por refeicao) apos {} tentativas, "
                        + "a usar o melhor conjunto obtido ({} receitas)",
                    minPerTag, MAX_ATTEMPTS, bestItems.size());
                return persistPoolItems(userId, bestItems, eligibleRecipeById);
            } catch (Exception ex) {
                log.warn("Geracao de plano: falhou a persistir o melhor pool obtido: {}", ex.toString(), ex);
            }
        }

        log.warn("Geracao de plano: pool semanal nao foi composto, a usar fallback do catalogo publicado");
        return List.of();
    }

    /**
     * Junta as duas fontes do pool: receitas ja registadas que a IA
     * reaproveitou por {@code recipeId} (nenhuma persistencia extra --
     * ja existem no catalogo) e receitas novas geradas a partir de
     * ingredientes, gravadas como {@code AI_GENERATED} via
     * {@link RecipeService#createGenerated}.
     */
    private List<Recipe> persistPoolItems(Long userId, List<PoolItem> items, Map<Long, Recipe> eligibleRecipeById) {
        List<Recipe> result = new ArrayList<>();
        for (PoolItem item : items) {
            if (item.existingRecipeId() != null) {
                Recipe recipe = eligibleRecipeById.get(item.existingRecipeId());
                if (recipe != null) {
                    result.add(recipe);
                }
                continue;
            }
            GeneratedRecipeDraft draft = item.draft();
            result.add(recipeService.createGenerated(
                userId,
                draft.name(),
                draft.description(),
                draft.mealTag(),
                draft.prepMinutes(),
                draft.ingredients(),
                draft.steps()
            ));
        }
        return result;
    }

    private Map<MealSlot, Long> countItemsBySlot(List<PoolItem> items, List<MealSlot> slots) {
        Map<MealSlot, Long> countBySlot = new HashMap<>();
        for (PoolItem item : items) {
            for (MealSlot slot : slots) {
                if (matchesMealSlotTag(item.mealTag(), slot)) {
                    countBySlot.merge(slot, 1L, Long::sum);
                }
            }
        }
        return countBySlot;
    }

    /**
     * Verdadeiro so' se, para CADA slot pedido, existirem pelo menos
     * minPerTag receitas no pool (reaproveitadas ou novas) cujo mealTag
     * corresponda a esse slot -- garante que normalizeAssignment tera'
     * opcoes suficientes para nao repetir a mesma receita mais de
     * minPerTag vezes nessa refeicao.
     */
    private boolean hasSufficientVariety(List<PoolItem> items, List<MealSlot> slots, int minPerTag) {
        Map<MealSlot, Long> countBySlot = countItemsBySlot(items, slots);
        return slots.stream().allMatch(slot -> countBySlot.getOrDefault(slot, 0L) >= minPerTag);
    }

    /**
     * Pontuacao usada para escolher a "melhor tentativa" quando nenhuma
     * atinge hasSufficientVariety -- soma, por slot, quantas receitas ha'
     * ate' ao minimo pedido (nao conta excedente alem de minPerTag). Ao
     * contrario de comparar so' o tamanho total, penaliza um pool grande
     * mas desiquilibrado (ex: 5 receitas todas para o mesmo slot, 0 para
     * outro) contra um pool mais pequeno mas mais equilibrado.
     */
    private int varietyScore(List<PoolItem> items, List<MealSlot> slots, int minPerTag) {
        Map<MealSlot, Long> countBySlot = countItemsBySlot(items, slots);
        return slots.stream()
            .mapToInt(slot -> (int) Math.min(countBySlot.getOrDefault(slot, 0L), minPerTag))
            .sum();
    }

    private Map<Integer, Map<MealSlot, Long>> requestAssignmentFromAi(
        ClientProfile profile, List<Recipe> eligible, int days, List<MealSlot> slots, String correctionNote
    ) {
        Set<Long> eligibleIds = eligible.stream().map(Recipe::id).collect(Collectors.toCollection(LinkedHashSet::new));

        JsonNode aiPlan = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS && aiPlan == null; attempt++) {
            try {
                String answer = chatClient.prompt()
                    .system(systemPrompt())
                    .user(userPrompt(profile, eligible, days, slots, correctionNote))
                    .options(mealPlanResponseOptions())
                    .call()
                    .content();
                JsonNode parsed = objectMapper.readTree(answer);
                if (isStructurallyValid(parsed)) {
                    aiPlan = parsed;
                    log.info("Geracao de plano: IA respondeu com sucesso na tentativa {}/{}", attempt, MAX_ATTEMPTS);
                } else {
                    log.warn("Geracao de plano: tentativa {}/{} devolveu resposta estruturalmente invalida: {}",
                        attempt, MAX_ATTEMPTS, answer);
                }
            } catch (Exception ex) {
                log.warn("Geracao de plano: tentativa {}/{} falhou: {}", attempt, MAX_ATTEMPTS, ex.toString(), ex);
            }
        }

        if (aiPlan == null) {
            log.warn("Geracao de plano: IA esgotou {} tentativas sem resposta valida, geracao falha", MAX_ATTEMPTS);
            throw new ServiceException(ErrorCode.LSA013_AI_UNAVAILABLE);
        }

        return normalizeAssignment(aiPlan, eligibleIds, eligible, days, slots);
    }

    private OpenAiChatOptions mealPlanResponseOptions() {
        return OpenAiChatOptions.builder()
            .responseFormat(ResponseFormat.builder()
                .type(ResponseFormat.Type.JSON_SCHEMA)
                .jsonSchema(ResponseFormat.JsonSchema.builder()
                    .name("meal_plan")
                    .schema(MEAL_PLAN_JSON_SCHEMA)
                    .strict(true)
                    .build())
                .build())
            .build();
    }

    private OpenAiChatOptions weeklyPoolResponseOptions() {
        return OpenAiChatOptions.builder()
            .responseFormat(ResponseFormat.builder()
                .type(ResponseFormat.Type.JSON_SCHEMA)
                .jsonSchema(ResponseFormat.JsonSchema.builder()
                    .name("weekly_recipe_pool")
                    .schema(WEEKLY_RECIPE_POOL_JSON_SCHEMA)
                    .strict(true)
                    .build())
                .build())
            .build();
    }

    private boolean isStructurallyValid(JsonNode parsed) {
        return parsed != null && parsed.path("days").isArray();
    }

    private ObjectNode emptyAiPlan() {
        ObjectNode node = objectMapper.createObjectNode();
        node.putArray("days");
        return node;
    }

    private List<PoolItem> parseGeneratedPool(
        JsonNode parsed, Set<Long> eligibleIngredientIds, Map<Long, Recipe> eligibleRecipeById
    ) {
        JsonNode recipesNode = parsed == null ? null : parsed.path("recipes");
        if (recipesNode == null || !recipesNode.isArray()) {
            return List.of();
        }
        List<PoolItem> items = new ArrayList<>();
        for (JsonNode recipeNode : recipesNode) {
            PoolItem item = parseGeneratedPoolItem(recipeNode, eligibleIngredientIds, eligibleRecipeById);
            if (item != null) {
                items.add(item);
            }
        }
        return items;
    }

    /**
     * Cada entrada do pool e' ou a reutilizacao de uma receita ja registada
     * ({@code recipeId} valido, presente no catalogo elegivel recebido --
     * qualquer outro campo dessa entrada e' ignorado) ou uma receita nova
     * composta a partir de ingredientes ({@code recipeId} nulo/ausente).
     * Um {@code recipeId} nao nulo mas fora do catalogo elegivel e'
     * alucinacao -- a entrada e' descartada, nao a chamada inteira (mesmo
     * principio do resto da classe: nunca confiar num id inventado).
     */
    private PoolItem parseGeneratedPoolItem(
        JsonNode parsed, Set<Long> eligibleIngredientIds, Map<Long, Recipe> eligibleRecipeById
    ) {
        JsonNode recipeIdNode = parsed == null ? null : parsed.path("recipeId");
        long recipeId = recipeIdNode != null && recipeIdNode.isNumber() ? recipeIdNode.asLong() : -1;
        if (recipeId > 0) {
            Recipe recipe = eligibleRecipeById.get(recipeId);
            return recipe == null ? null : new PoolItem(recipeId, null, recipe.mealTag());
        }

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
        GeneratedRecipeDraft draft = new GeneratedRecipeDraft(
            name.trim(),
            text(parsed, "description"),
            mealTag.trim(),
            parsed.path("prepMinutes").isInt() ? Math.max(0, parsed.path("prepMinutes").asInt()) : 0,
            ingredients,
            steps
        );
        return new PoolItem(null, draft, draft.mealTag());
    }

    /**
     * Constroi, para cada dia x refeicao, o {@code recipeId} final: o
     * escolhido pela IA se for um id real do catalogo elegivel recebido,
     * senao um id de fallback determinístico — nunca um id inventado pela
     * IA, nunca um slot vazio. O fallback prefere uma receita cujo
     * {@code mealTag} corresponda ao {@code MealSlot} desse slot especifico
     * (rotacao so' dentro desse subconjunto, ver {@link #matchesMealSlot}); so
     * recorre a rotacao pelo catalogo elegivel inteiro se nenhuma receita
     * tiver {@code mealTag} compativel com o slot.
     */
    private Map<Integer, Map<MealSlot, Long>> normalizeAssignment(
        JsonNode aiPlan, Set<Long> eligibleIds, List<Recipe> eligible, int days, List<MealSlot> slots
    ) {
        Map<Integer, Map<String, Long>> aiByDay = new HashMap<>();
        JsonNode daysNode = aiPlan.path("days");
        if (daysNode.isArray()) {
            for (JsonNode dayNode : daysNode) {
                int dayIndex = dayNode.path("day").asInt(-1);
                if (dayIndex < 1 || dayIndex > days) {
                    continue;
                }
                Map<String, Long> slotMap = aiByDay.computeIfAbsent(dayIndex, k -> new HashMap<>());
                JsonNode mealsNode = dayNode.path("meals");
                if (mealsNode.isArray()) {
                    for (JsonNode mealNode : mealsNode) {
                        String slot = mealNode.path("mealSlot").isTextual() ? mealNode.path("mealSlot").asText() : null;
                        JsonNode recipeIdNode = mealNode.path("recipeId");
                        long recipeId = recipeIdNode.isNumber() ? recipeIdNode.asLong() : -1;
                        if (slot != null && recipeId > 0 && eligibleIds.contains(recipeId)) {
                            slotMap.put(slot, recipeId);
                        }
                    }
                }
            }
        }

        Map<MealSlot, List<Recipe>> matchingBySlot = slots.stream()
            .collect(Collectors.toMap(
                slot -> slot,
                slot -> eligible.stream().filter(recipe -> matchesMealSlot(recipe, slot)).toList()
            ));
        Map<MealSlot, Integer> matchCursor = new HashMap<>();
        int fallbackCursor = 0;

        Map<Integer, Map<MealSlot, Long>> result = new LinkedHashMap<>();
        for (int day = 1; day <= days; day++) {
            Map<MealSlot, Long> daySlots = new LinkedHashMap<>();
            Map<String, Long> aiDay = aiByDay.getOrDefault(day, Map.of());
            for (MealSlot slot : slots) {
                Long recipeId = aiDay.get(slot.name());
                if (recipeId == null) {
                    List<Recipe> matches = matchingBySlot.getOrDefault(slot, List.of());
                    if (!matches.isEmpty()) {
                        int cursor = matchCursor.merge(slot, 1, Integer::sum) - 1;
                        recipeId = matches.get(cursor % matches.size()).id();
                    } else {
                        recipeId = eligible.get(fallbackCursor % eligible.size()).id();
                        fallbackCursor++;
                    }
                }
                daySlots.put(slot, recipeId);
            }
            result.put(day, daySlots);
        }
        return result;
    }

    private boolean matchesMealSlot(Recipe recipe, MealSlot mealSlot) {
        return matchesMealSlotTag(recipe.mealTag(), mealSlot);
    }

    private boolean matchesMealSlotTag(String mealTag, MealSlot mealSlot) {
        if (mealSlot == null || mealTag == null) {
            return false;
        }
        return normalizeForMealSlotMatch(mealTag).equals(normalizeForMealSlotMatch(mealSlot.name()));
    }

    private String normalizeForMealSlotMatch(String value) {
        String withoutAccents = Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return withoutAccents.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private String systemPrompt() {
        return """
            Es um planeador de refeicoes para clientes em Mocambique.
            Tem em conta o objectivo do cliente (perder peso, ganhar massa, comer melhor, gerir condicao)
            e as suas restricoes de saude/alergia (ja aplicadas na lista abaixo) ao escolher.
            Para cada dia do mes e cada refeicao do dia, escolhe UM recipeId da lista de receitas
            elegiveis fornecida -- essa lista e' o catalogo real, ja registado pelo admin.
            Usa apenas os ids recebidos - nunca inventes um recipeId novo nem uma receita nova.
            Varia as escolhas ao longo do mes; so' repete uma receita quando rigorosamente nao houver outra
            alternativa elegivel compativel com essa refeicao.
            Nao escolhas so' pelas percentagens nutricionais -- prioridade: 1) seguranca/restricoes/alergias,
            2) objectivo do cliente, 3) numero de pessoas, 4) equilibrio nutricional, 5) variedade
            (evita repetir excessivamente frango/peixe/arroz/batata/tomate/cenoura/couve quando houver
            alternativa no catalogo), 6) disponibilidade no catalogo, 7) sabor/combinacao.
            Responde APENAS com JSON, sem texto a volta, no formato:
            {"days":[{"day":1,"meals":[{"mealSlot":"PEQUENO_ALMOCO","recipeId":12}]}]}
            """;
    }

    private String weeklyPoolSystemPrompt(int minPerTag, int slotCount) {
        return aiPromptService.getContent(PromptKey.WEEKLY_POOL_SYSTEM)
            .formatted(
                minPerTag,
                slotCount,
                minPerTag * slotCount,
                minPerTag,
                aiPromptService.getContent(PromptKey.MEAL_COMPOSITION_RULES)
            );
    }

    private String userPrompt(ClientProfile profile, List<Recipe> eligible, int days, List<MealSlot> slots, String correctionNote) {
        return """
            Perfil do cliente: objectivo=%s, refeicoes por dia=%d.
            %s
            Gera um plano para %d dias, com as refeicoes: %s.
            %s
            Receitas elegiveis:
            %s
            """.formatted(
                profile == null || profile.goal() == null ? "nao definido" : profile.goal(),
                slots.size(),
                safetyProfileBlock(profile),
                days,
                slots.stream().map(Enum::name).collect(Collectors.joining(", ")),
                correctionNote,
                recipePrompt(eligible)
            );
    }

    private String weeklyPoolUserPrompt(
        ClientProfile profile,
        List<Recipe> styleReferences,
        List<Ingredient> eligibleIngredients,
        List<MealSlot> slots,
        String correctionNote
    ) {
        return """
            Perfil do cliente: objectivo=%s, refeicoes por dia=%d.
            %s
            Slots que o pool deve cobrir: %s.
            %s
            Ingredientes elegiveis para compor receitas novas (usa apenas estes ids):
            %s

            Receitas ja registadas e elegiveis, reaproveitaveis por recipeId:
            %s
            """.formatted(
                profile == null || profile.goal() == null ? "nao definido" : profile.goal(),
                slots.size(),
                safetyProfileBlock(profile),
                slots.stream().map(Enum::name).collect(Collectors.joining(", ")),
                correctionNote,
                ingredientPrompt(eligibleIngredients),
                recipePrompt(styleReferences)
            );
    }

    /**
     * Bloco de seguranca do perfil injectado em todos os prompts de
     * composicao/atribuicao -- a decisao de filtrar por doenca/alergia/
     * exclusao deixou de ser feita em Java ({@link RecipeCatalogService#eligibleForAiComposition},
     * {@link IngredientCatalogService#eligibleFor}) e passa a ser delegada
     * inteiramente a IA, validada depois por {@code MealSafetyCheckerService}.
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

    // ---- apoio ------------------------------------------------------------

    private void ensureProfileComplete(ClientProfile profile) {
        if (profile == null || profile.goal() == null || !profile.medicalDisclaimerAccepted()) {
            throw new ServiceException(ErrorCode.LSA010_PROFILE_INCOMPLETE);
        }
    }

    private List<MealSlot> slotsFor(ClientProfile profile) {
        int mealsPerDay = profile != null && profile.mealsPerDay() != null ? profile.mealsPerDay() : 3;
        int count = Math.max(2, Math.min(mealsPerDay, ALL_SLOTS.size()));
        return ALL_SLOTS.subList(0, count);
    }

    private JsonNode buildProfileSnapshot(ClientProfile profile) {
        ObjectNode node = objectMapper.createObjectNode();
        if (profile == null) {
            return node;
        }
        node.put("goal", profile.goal() != null ? profile.goal().name() : null);
        node.put("mealsPerDay", profile.mealsPerDay());
        node.put("householdSize", profile.householdSize());
        ArrayNode healthConditions = node.putArray("healthConditions");
        profile.healthConditions().forEach(healthConditions::add);
        ArrayNode allergies = node.putArray("allergies");
        profile.allergies().forEach(allergies::add);
        ArrayNode exclusions = node.putArray("foodExclusions");
        profile.foodExclusions().forEach(exclusions::add);
        ArrayNode dietary = node.putArray("dietaryPreferences");
        profile.dietaryPreferences().forEach(dietary::add);
        return node;
    }

    private String weekdayLabel(LocalDate date) {
        String raw = date.getDayOfWeek().getDisplayName(TextStyle.FULL, PT);
        return raw.isEmpty() ? raw : Character.toUpperCase(raw.charAt(0)) + raw.substring(1);
    }

    /**
     * Media ponderada pelo kcal de cada receita do dia — aproximacao (as
     * percentagens de cada receita sao relativas ao kcal dessa propria
     * receita), mas suficiente para o resumo diario; mesma logica de
     * aproximacao documentada em {@code RecipeMacroCalculator} para unidades.
     */
    private DayMacros aggregateDay(List<Recipe> dayRecipes) {
        BigDecimal totalKcal = BigDecimal.ZERO;
        BigDecimal proteinWeighted = BigDecimal.ZERO;
        BigDecimal carbsWeighted = BigDecimal.ZERO;
        BigDecimal fatWeighted = BigDecimal.ZERO;
        BigDecimal fiberWeighted = BigDecimal.ZERO;

        for (Recipe recipe : dayRecipes) {
            BigDecimal kcal = recipe.kcal() == null ? BigDecimal.ZERO : recipe.kcal();
            totalKcal = totalKcal.add(kcal);
            proteinWeighted = proteinWeighted.add(kcal.multiply(BigDecimal.valueOf(nz(recipe.proteinPct()))));
            carbsWeighted = carbsWeighted.add(kcal.multiply(BigDecimal.valueOf(nz(recipe.carbsPct()))));
            fatWeighted = fatWeighted.add(kcal.multiply(BigDecimal.valueOf(nz(recipe.fatPct()))));
            fiberWeighted = fiberWeighted.add(kcal.multiply(BigDecimal.valueOf(nz(recipe.fiberPct()))));
        }

        if (totalKcal.signum() <= 0) {
            return new DayMacros(BigDecimal.ZERO, 0, 0, 0, 0);
        }

        return new DayMacros(
            totalKcal.setScale(2, RoundingMode.HALF_UP),
            weightedPct(proteinWeighted, totalKcal),
            weightedPct(carbsWeighted, totalKcal),
            weightedPct(fatWeighted, totalKcal),
            weightedPct(fiberWeighted, totalKcal)
        );
    }

    private int weightedPct(BigDecimal weighted, BigDecimal totalKcal) {
        return weighted.divide(totalKcal, 0, RoundingMode.HALF_UP).intValue();
    }

    private int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.path(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record DayMacros(BigDecimal totalKcal, Integer proteinPct, Integer carbsPct, Integer fatPct, Integer fiberPct) {
    }

    /**
     * Uma entrada do pool semanal: ou {@code existingRecipeId} (receita
     * reaproveitada do catalogo do admin) ou {@code draft} (receita nova
     * gerada a partir de ingredientes) -- exactamente um dos dois e' nao
     * nulo. {@code mealTag} e' resolvido em ambos os casos (do catalogo ou
     * do draft) para a contagem de variedade por slot em
     * {@link #countItemsBySlot}.
     */
    private record PoolItem(Long existingRecipeId, GeneratedRecipeDraft draft, String mealTag) {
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

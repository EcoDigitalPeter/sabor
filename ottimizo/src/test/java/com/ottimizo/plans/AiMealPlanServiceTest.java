package com.ottimizo.plans;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ottimizo.catalog.Ingredient;
import com.ottimizo.catalog.IngredientCatalogService;
import com.ottimizo.catalog.MealFeedbackService;
import com.ottimizo.catalog.Recipe;
import com.ottimizo.catalog.RecipeCatalogService;
import com.ottimizo.catalog.RecipeImageService;
import com.ottimizo.catalog.RecipeService;
import com.ottimizo.catalog.RecipeSnapshotFactory;
import com.ottimizo.common.audit.AuditService;
import com.ottimizo.common.error.ErrorCode;
import com.ottimizo.common.error.ServiceException;
import com.ottimizo.common.security.CurrentUser;
import com.ottimizo.common.security.Role;
import com.ottimizo.profile.ClientProfile;
import com.ottimizo.profile.ClientProfileRepository;
import com.ottimizo.profile.Goal;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * BE-C03 — {@link AiMealPlanService}. Cobre: guardas sincronas de
 * {@code requestGeneration}/{@code createGeneration} (perfil incompleto,
 * geracao em curso, limite diario) e o processamento assincrono
 * ({@code generateAsync}): resposta valida da IA, normalizacao de um
 * {@code recipeId} alucinado (fora do catalogo elegivel), esgotamento de
 * retries, e catalogo elegivel vazio.
 *
 * <p>{@code self} (auto-referencia usada em produçao para os proxies de
 * {@code @Async}/{@code @Transactional}) e apontado para a propria instancia
 * em teste — sem container Spring nao ha proxy nenhum, por isso chamar
 * {@code self.metodo(...)} aqui e equivalente a uma chamada directa,
 * incluindo {@code generateAsync}, que corre de forma sincrona (conveniente
 * para testar sem esperar por threads).
 */
@ExtendWith(MockitoExtension.class)
class AiMealPlanServiceTest {

    @Mock
    private MealGenerationRepository mealGenerations;
    @Mock
    private MealPlanRepository mealPlans;
    @Mock
    private MealPlanDayRepository mealPlanDays;
    @Mock
    private MealPlanEntryRepository mealPlanEntries;
    @Mock
    private ClientProfileRepository clientProfiles;
    @Mock
    private RecipeCatalogService recipeCatalogService;
    @Mock
    private IngredientCatalogService ingredientCatalogService;
    @Mock
    private MealFeedbackService mealFeedbackService;
    @Mock
    private RecipeService recipeService;
    @Mock
    private RecipeImageService recipeImageService;
    @Mock
    private AuditService audit;
    @Mock
    private AiPromptService aiPromptService;
    @Mock
    private MealSafetyCheckerService mealSafetyCheckerService;
    @Mock
    private ChatClient.Builder chatClientBuilder;
    @Mock
    private ChatClient chatClient;
    @Mock
    private ChatClient.ChatClientRequestSpec requestSpec;
    @Mock
    private ChatClient.CallResponseSpec callResponseSpec;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RecipeSnapshotFactory recipeSnapshotFactory = new RecipeSnapshotFactory(objectMapper);

    private AiMealPlanService service;

    /** "Linha" da MealGeneration em teste — mesma referencia devolvida por save()/findById(), simulando uma tabela de 1 linha. */
    private final MealGeneration[] savedGeneration = new MealGeneration[1];

    private static final Long USER_ID = 42L;

    @BeforeEach
    void setUp() {
        when(chatClientBuilder.build()).thenReturn(chatClient);
        service = new AiMealPlanService(
            mealGenerations, mealPlans, mealPlanDays, mealPlanEntries,
            clientProfiles, recipeCatalogService, ingredientCatalogService, mealFeedbackService, recipeService, recipeSnapshotFactory,
            recipeImageService, audit, aiPromptService, mealSafetyCheckerService, chatClientBuilder, objectMapper, null
        );
        ReflectionTestUtils.setField(service, "self", service);

        org.mockito.Mockito.lenient().when(mealGenerations.save(any())).thenAnswer(inv -> {
            MealGeneration generation = inv.getArgument(0);
            if (generation.id() == null) {
                ReflectionTestUtils.setField(generation, "id", 900L);
            }
            savedGeneration[0] = generation;
            return generation;
        });
        org.mockito.Mockito.lenient().when(mealGenerations.findById(900L)).thenAnswer(inv -> Optional.ofNullable(savedGeneration[0]));
        org.mockito.Mockito.lenient().when(mealPlans.save(any())).thenAnswer(inv -> {
            MealPlan plan = inv.getArgument(0);
            ReflectionTestUtils.setField(plan, "id", 500L);
            return plan;
        });
        org.mockito.Mockito.lenient().when(mealPlanDays.save(any())).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(mealPlanEntries.save(any())).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(recipeImageService.ensureGenerated(any()))
            .thenReturn(null);
        org.mockito.Mockito.lenient().when(ingredientCatalogService.eligibleFor(any()))
            .thenReturn(List.of());
        org.mockito.Mockito.lenient().when(mealSafetyCheckerService.check(any(), any()))
            .thenReturn(MealSafetyCheckerService.CheckResult.ok());
        org.mockito.Mockito.lenient().when(aiPromptService.getContent(PromptKey.WEEKLY_POOL_SYSTEM))
            .thenReturn("""
                Es um chef planeador que compoe um pool semanal de receitas para Mocambique, combinando
                o catalogo de receitas ja registadas pelo admin com receitas novas que crias a partir dos
                ingredientes elegiveis.
                Cria o pool com pelo menos %d receitas distintas para cada uma das %d refeicoes pedidas
                (minimo de %d receitas no total) -- isto e' essencial para que nenhuma receita se repita
                mais de %d vezes na mesma semana. Podes incluir mais do que o minimo se fizer sentido.

                %s

                Responde APENAS com JSON, sem texto a volta, no formato:
                {"recipes":[{"recipeId":null,"name":"...","description":"...","mealTag":"almoco","prepMinutes":20,
                  "ingredients":[{"ingredientId":7,"quantity":150,"unit":"g"}],"steps":["...","..."]}]}
                """);
        org.mockito.Mockito.lenient().when(aiPromptService.getContent(PromptKey.MEAL_COMPOSITION_RULES))
            .thenReturn("Regras de composicao.");
    }

    // ---- guardas sincronas (createGeneration) ------------------------------

    @Test
    void requestGeneration_semPerfil_lancaProfileIncomplete() {
        CurrentUser actor = clientUser(USER_ID);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.requestGeneration(actor))
            .isInstanceOf(ServiceException.class)
            .extracting("code")
            .isEqualTo(ErrorCode.LSA010_PROFILE_INCOMPLETE);

        verify(mealGenerations, never()).save(any());
    }

    @Test
    void requestGeneration_perfilSemDisclaimerAceite_lancaProfileIncomplete() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 3);
        ReflectionTestUtils.setField(profile, "medicalDisclaimerAccepted", false);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));

        assertThatThrownBy(() -> service.requestGeneration(actor))
            .isInstanceOf(ServiceException.class)
            .extracting("code")
            .isEqualTo(ErrorCode.LSA010_PROFILE_INCOMPLETE);
    }

    @Test
    void requestGeneration_jaExisteGeracaoEmCurso_lancaGenerationInProgress() {
        CurrentUser actor = clientUser(USER_ID);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(completeProfile(USER_ID, 3)));
        when(mealGenerations.existsByUserIdAndKindAndStatus(USER_ID, MealGenerationKind.MONTHLY_PLAN, MealGenerationStatus.GENERATING))
            .thenReturn(true);

        assertThatThrownBy(() -> service.requestGeneration(actor))
            .isInstanceOf(ServiceException.class)
            .extracting("code")
            .isEqualTo(ErrorCode.LSA011_GENERATION_IN_PROGRESS);

        verify(mealGenerations, never()).save(any());
    }

    @Test
    void requestGeneration_limiteDiarioAtingido_lancaGenerationLimit() {
        CurrentUser actor = clientUser(USER_ID);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(completeProfile(USER_ID, 3)));
        when(mealGenerations.existsByUserIdAndKindAndStatus(USER_ID, MealGenerationKind.MONTHLY_PLAN, MealGenerationStatus.GENERATING))
            .thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(eq(USER_ID), eq(MealGenerationKind.MONTHLY_PLAN), any(OffsetDateTime.class)))
            .thenReturn(3L); // dailyLimit por omissao = 3

        assertThatThrownBy(() -> service.requestGeneration(actor))
            .isInstanceOf(ServiceException.class)
            .extracting("code")
            .isEqualTo(ErrorCode.LSA012_GENERATION_LIMIT);

        verify(mealGenerations, never()).save(any());
    }

    // ---- geracao assincrona -------------------------------------------------

    @Test
    void requestGeneration_catalogoVazio_marcaGeracaoComoFailed_comInsufficientCatalog() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any())).thenReturn(List.of());

        service.requestGeneration(actor);

        verify(mealGenerations, times(2)).save(any()); // 1: GENERATING; 2: FAILED
        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.FAILED);
        assertThat(lastSavedGeneration().errorCode()).isEqualTo(ErrorCode.LSA018_INSUFFICIENT_CATALOG.name());
        verify(mealPlans, never()).save(any());
        verify(chatClient, never()).prompt();
    }

    @Test
    void generateAsync_iaEsgotaTentativas_distribuiFallbackDoCatalogoEMarcaReady() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any())).thenReturn(List.of(recipeWithKcal(1L, 500)));

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenThrow(new RuntimeException("IA indisponivel"));

        service.requestGeneration(actor);

        verify(callResponseSpec, times(2)).content(); // MAX_ATTEMPTS = 2
        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
        assertThat(lastSavedGeneration().errorCode()).isNull();
        verify(mealPlans).save(any());
    }

    @Test
    void generateAsync_respostaValida_geraPlanoComEntradasParaTodosOsDiasEfeicoes() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2); // 2 refeicoes/dia -> PEQUENO_ALMOCO, ALMOCO
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());

        Recipe recipeA = recipeWithKcal(10L, 400);
        Recipe recipeB = recipeWithKcal(11L, 600);
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any())).thenReturn(List.of(recipeA, recipeB));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        // So especifica o dia 1 — os restantes dias caem no fallback deterministico
        // (rotacao pelo catalogo elegivel), o que ja e coberto pelo teste seguinte.
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("""
            {"days":[{"day":1,"meals":[
                {"mealSlot":"PEQUENO_ALMOCO","recipeId":10},
                {"mealSlot":"ALMOCO","recipeId":11}
            ]}]}
            """);

        service.requestGeneration(actor);

        int firstWeekDays = Math.min(7, YearMonth.now().lengthOfMonth());
        verify(mealPlanDays, times(firstWeekDays)).save(any());
        verify(mealPlanEntries, times(firstWeekDays * 2)).save(any());
        verify(mealPlans).save(any());

        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
        assertThat(lastSavedGeneration().mealPlanId()).isEqualTo(500L);

        verify(audit).record(eq(USER_ID), eq("meal_plan.generation.ready"), eq("MealPlan"), eq(500L), any());
    }

    @Test
    void generateAsync_poolSemanalGeradoComSucesso_distribuiReceitasGeradasPorMealTag() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2); // PEQUENO_ALMOCO, ALMOCO
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any()))
            .thenReturn(List.of(recipeWithKcal(10L, 400, "almoco")));
        when(ingredientCatalogService.eligibleFor(any())).thenReturn(List.of(ingredientWithId(7L), ingredientWithId(8L)));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("""
            {"recipes":[
              {"name":"Papa de aveia e banana","description":"Pequeno-almoco simples.","mealTag":"pequeno-almoco","prepMinutes":10,
               "ingredients":[{"ingredientId":7,"quantity":80,"unit":"g"}],"steps":["Cozinhar a aveia."]},
              {"name":"Arroz com feijao nhemba","description":"Almoco saciante.","mealTag":"almoco","prepMinutes":30,
               "ingredients":[{"ingredientId":8,"quantity":180,"unit":"g"}],"steps":["Cozer o feijao."]}
            ]}
            """);
        when(recipeService.createGenerated(eq(USER_ID), eq("Papa de aveia e banana"), anyString(), eq("pequeno-almoco"), eq(10), any(), any()))
            .thenReturn(recipeWithKcal(80L, 300, "pequeno-almoco"));
        when(recipeService.createGenerated(eq(USER_ID), eq("Arroz com feijao nhemba"), anyString(), eq("almoco"), eq(30), any(), any()))
            .thenReturn(recipeWithKcal(81L, 650, "almoco"));

        service.requestGeneration(actor);

        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
        var entryCaptor = org.mockito.ArgumentCaptor.forClass(MealPlanEntry.class);
        int firstWeekDays = Math.min(7, YearMonth.now().lengthOfMonth());
        verify(mealPlanEntries, times(firstWeekDays * 2)).save(entryCaptor.capture());
        assertThat(entryCaptor.getAllValues())
            .filteredOn(entry -> entry.mealSlot() == MealSlot.PEQUENO_ALMOCO)
            .extracting(MealPlanEntry::recipeId)
            .allMatch(id -> id.equals(80L));
        assertThat(entryCaptor.getAllValues())
            .filteredOn(entry -> entry.mealSlot() == MealSlot.ALMOCO)
            .extracting(MealPlanEntry::recipeId)
            .allMatch(id -> id.equals(81L));
        verify(recipeService, times(2)).createGenerated(eq(USER_ID), anyString(), anyString(), anyString(), any(), any(), any());
    }

    @Test
    void generateAsync_poolSemanal_pedeVariedadeEscaladaComOsDiasDaSemana() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2); // PEQUENO_ALMOCO, ALMOCO -> 2 slots
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any()))
            .thenReturn(List.of(recipeWithKcal(10L, 400, "almoco")));
        when(ingredientCatalogService.eligibleFor(any())).thenReturn(List.of(ingredientWithId(7L)));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("{\"recipes\":[]}");

        service.requestGeneration(actor);

        var systemCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(requestSpec, org.mockito.Mockito.atLeastOnce()).system(systemCaptor.capture());
        assertThat(systemCaptor.getAllValues())
            .anyMatch(prompt -> prompt.contains("pelo menos 7 receitas distintas para cada uma das 2 refeicoes pedidas"));
        assertThat(systemCaptor.getAllValues())
            .noneMatch(prompt -> prompt.contains("Cria 6 a 8 receitas"));
        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
    }

    @Test
    void generateAsync_receitaSemImagem_geraImagemAntesDeGravarSnapshot() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());

        Recipe recipe = recipeWithKcal(21L, 500);
        Recipe recipeWithImage = recipeWithKcal(21L, 500);
        recipeWithImage.applyImage("https://proj.supabase.co/storage/v1/object/public/recipe-images/receitas/21.png");
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any())).thenReturn(List.of(recipe));
        when(recipeImageService.ensureGenerated(21L)).thenReturn(recipeWithImage);
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("""
            {"days":[{"day":1,"meals":[
                {"mealSlot":"PEQUENO_ALMOCO","recipeId":21},
                {"mealSlot":"ALMOCO","recipeId":21}
            ]}]}
            """);

        service.requestGeneration(actor);

        verify(recipeImageService).ensureGenerated(21L);
        var entryCaptor = org.mockito.ArgumentCaptor.forClass(MealPlanEntry.class);
        verify(mealPlanEntries, times(Math.min(7, YearMonth.now().lengthOfMonth()) * 2)).save(entryCaptor.capture());
        assertThat(entryCaptor.getAllValues().get(0).recipeSnapshot().path("imageUrl").asText())
            .isEqualTo("https://proj.supabase.co/storage/v1/object/public/recipe-images/receitas/21.png");
    }

    @Test
    void generateAsync_falhaImagem_naoFalhaPlano() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());

        Recipe recipe = recipeWithKcal(22L, 500);
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any())).thenReturn(List.of(recipe));
        when(recipeImageService.ensureGenerated(22L)).thenThrow(new ServiceException(ErrorCode.LSA025_IMAGE_GENERATION_FAILED));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("""
            {"days":[{"day":1,"meals":[
                {"mealSlot":"PEQUENO_ALMOCO","recipeId":22},
                {"mealSlot":"ALMOCO","recipeId":22}
            ]}]}
            """);

        service.requestGeneration(actor);

        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
        var entryCaptor = org.mockito.ArgumentCaptor.forClass(MealPlanEntry.class);
        verify(mealPlanEntries, times(Math.min(7, YearMonth.now().lengthOfMonth()) * 2)).save(entryCaptor.capture());
        assertThat(entryCaptor.getAllValues().get(0).recipeSnapshot().has("imageUrl")).isFalse();
    }

    @Test
    void generateAsync_recipeIdAlucinado_eDescartadoEsubstituidoPorFallbackDoCatalogo() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());

        Recipe onlyEligible = recipeWithKcal(77L, 500);
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any())).thenReturn(List.of(onlyEligible));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        // 9999 nao existe no catalogo elegivel -> tem de ser descartado e substituido
        when(callResponseSpec.content()).thenReturn("""
            {"days":[{"day":1,"meals":[
                {"mealSlot":"PEQUENO_ALMOCO","recipeId":9999},
                {"mealSlot":"ALMOCO","recipeId":77}
            ]}]}
            """);

        service.requestGeneration(actor);

        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
        var entryCaptor = org.mockito.ArgumentCaptor.forClass(MealPlanEntry.class);
        verify(mealPlanEntries, times(Math.min(7, YearMonth.now().lengthOfMonth()) * 2)).save(entryCaptor.capture());
        assertThat(entryCaptor.getAllValues())
            .extracting(MealPlanEntry::recipeId)
            .allMatch(id -> id.equals(77L)); // unico elegivel -> tanto o valido como o fallback do alucinado apontam para ele
    }

    @Test
    void generateAsync_arquivaPlanoActivoAnterior_antesDeCriarONovo() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any())).thenReturn(List.of(recipeWithKcal(1L, 500)));

        MealPlan oldActive = new MealPlan(USER_ID, java.time.LocalDate.now().minusMonths(1).withDayOfMonth(1), objectMapper.createObjectNode());
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.of(oldActive));

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("{\"days\":[]}");

        service.requestGeneration(actor);

        assertThat(oldActive.status()).isEqualTo(MealPlanStatus.ARCHIVED);
    }

    @Test
    void generateAsync_iaNaoRespondeSlot_fallbackPrefereReceitaComMealTagCorrespondente() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 4); // 4 refeicoes/dia -> todos os slots
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());

        Recipe pequenoAlmoco = recipeWithKcal(50L, 400, "pequeno-almoco");
        Recipe jantar = recipeWithKcal(51L, 600, "jantar");
        Recipe lanche = recipeWithKcal(52L, 200, "lanche");
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any()))
            .thenReturn(List.of(pequenoAlmoco, jantar, lanche));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        // IA nao devolve nenhum dia -- todos os slots de todos os dias caem no fallback.
        when(callResponseSpec.content()).thenReturn("{\"days\":[]}");

        service.requestGeneration(actor);

        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
        var entryCaptor = org.mockito.ArgumentCaptor.forClass(MealPlanEntry.class);
        int firstWeekDays = Math.min(7, YearMonth.now().lengthOfMonth());
        verify(mealPlanEntries, times(firstWeekDays * 4)).save(entryCaptor.capture());

        // Cada slot so' tem UMA receita elegivel com mealTag compativel -- se o fallback
        // fosse rotacao cega pelo catalogo inteiro (comportamento antigo), estas
        // asserções falhariam assim que a rotacao avancasse para outra receita.
        assertThat(entryCaptor.getAllValues())
            .filteredOn(entry -> entry.mealSlot() == MealSlot.PEQUENO_ALMOCO)
            .extracting(MealPlanEntry::recipeId)
            .allMatch(id -> id.equals(50L));
        assertThat(entryCaptor.getAllValues())
            .filteredOn(entry -> entry.mealSlot() == MealSlot.JANTAR)
            .extracting(MealPlanEntry::recipeId)
            .allMatch(id -> id.equals(51L));
        assertThat(entryCaptor.getAllValues())
            .filteredOn(entry -> entry.mealSlot() == MealSlot.LANCHE)
            .extracting(MealPlanEntry::recipeId)
            .allMatch(id -> id.equals(52L));
    }

    @Test
    void generateAsync_poolNuncaAtingeVariedadeMinima_usaOMelhorConjuntoObtidoAposEsgotarTentativas() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2); // PEQUENO_ALMOCO, ALMOCO
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any()))
            .thenReturn(List.of(recipeWithKcal(10L, 400, "almoco")));
        when(ingredientCatalogService.eligibleFor(any())).thenReturn(List.of(ingredientWithId(7L)));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);

        String tentativaFraca = """
            {"recipes":[
              {"name":"Papas de aveia","description":"d","mealTag":"pequeno-almoco","prepMinutes":10,
               "ingredients":[{"ingredientId":7,"quantity":80,"unit":"g"}],"steps":["s"]}
            ]}
            """;
        String tentativaMelhor = """
            {"recipes":[
              {"name":"Papas de aveia","description":"d","mealTag":"pequeno-almoco","prepMinutes":10,
               "ingredients":[{"ingredientId":7,"quantity":80,"unit":"g"}],"steps":["s"]},
              {"name":"Omelete com legumes","description":"d","mealTag":"pequeno-almoco","prepMinutes":10,
               "ingredients":[{"ingredientId":7,"quantity":90,"unit":"g"}],"steps":["s"]},
              {"name":"Arroz com feijao","description":"d","mealTag":"almoco","prepMinutes":25,
               "ingredients":[{"ingredientId":7,"quantity":150,"unit":"g"}],"steps":["s"]}
            ]}
            """;
        when(callResponseSpec.content()).thenReturn(tentativaFraca, tentativaMelhor);

        java.util.concurrent.atomic.AtomicLong nextRecipeId = new java.util.concurrent.atomic.AtomicLong(80L);
        when(recipeService.createGenerated(eq(USER_ID), anyString(), anyString(), anyString(), any(), any(), any()))
            .thenAnswer(inv -> recipeWithKcal(nextRecipeId.getAndIncrement(), 400, inv.getArgument(3)));

        service.requestGeneration(actor);

        verify(callResponseSpec, times(2)).content(); // MAX_ATTEMPTS = 2, nenhuma tentativa atinge a variedade minima (3 por refeicao)
        verify(recipeService, times(3)).createGenerated(eq(USER_ID), anyString(), anyString(), anyString(), any(), any(), any());
        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
    }

    @Test
    void generateAsync_persistenciaDoMelhorPoolFalha_caiParaFallbackDoCatalogoEMarcaReady() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2); // PEQUENO_ALMOCO, ALMOCO
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any()))
            .thenReturn(List.of(recipeWithKcal(10L, 400, "almoco")));
        when(ingredientCatalogService.eligibleFor(any())).thenReturn(List.of(ingredientWithId(7L)));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);

        // Pool fraco (1 receita so' para pequeno-almoco, nenhuma para almoco) -- nunca atinge
        // hasSufficientVariety (minPerTag=3) nas MAX_ATTEMPTS tentativas do pool, e por nao
        // estar no formato {"days":[...]} tambem falha a validacao estrutural na chamada de
        // selecao por catalogo, caindo no fallback deterministico do catalogo.
        when(callResponseSpec.content()).thenReturn("""
            {"recipes":[
              {"name":"Papas de aveia","description":"d","mealTag":"pequeno-almoco","prepMinutes":10,
               "ingredients":[{"ingredientId":7,"quantity":80,"unit":"g"}],"steps":["s"]}
            ]}
            """);

        // Falha de persistencia no unico draft do "melhor conjunto obtido" apos esgotar
        // as tentativas -- sem o fix, esta excepcao propaga-se e marca a geracao FAILED.
        when(recipeService.createGenerated(eq(USER_ID), anyString(), anyString(), anyString(), any(), any(), any()))
            .thenThrow(new RuntimeException("falha de persistencia"));

        service.requestGeneration(actor);

        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
        assertThat(lastSavedGeneration().errorCode()).isNull();
        verify(mealPlans).save(any());
    }

    @Test
    void generateAsync_poolComVariedadeSuficienteNaPrimeiraTentativa_naoRepeteChamadaAI() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2); // PEQUENO_ALMOCO, ALMOCO
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any()))
            .thenReturn(List.of(recipeWithKcal(10L, 400, "almoco")));
        when(ingredientCatalogService.eligibleFor(any())).thenReturn(List.of(ingredientWithId(7L)));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("""
            {"recipes":[
              {"name":"Papas de aveia","description":"d","mealTag":"pequeno-almoco","prepMinutes":10,
               "ingredients":[{"ingredientId":7,"quantity":80,"unit":"g"}],"steps":["s"]},
              {"name":"Omelete com legumes","description":"d","mealTag":"pequeno-almoco","prepMinutes":10,
               "ingredients":[{"ingredientId":7,"quantity":90,"unit":"g"}],"steps":["s"]},
              {"name":"Papaia com iogurte","description":"d","mealTag":"pequeno-almoco","prepMinutes":5,
               "ingredients":[{"ingredientId":7,"quantity":100,"unit":"g"}],"steps":["s"]},
              {"name":"Pao integral com ovo","description":"d","mealTag":"pequeno-almoco","prepMinutes":8,
               "ingredients":[{"ingredientId":7,"quantity":85,"unit":"g"}],"steps":["s"]},
              {"name":"Batata-doce com ovo e abacate","description":"d","mealTag":"pequeno-almoco","prepMinutes":15,
               "ingredients":[{"ingredientId":7,"quantity":95,"unit":"g"}],"steps":["s"]},
              {"name":"Aveia com leite e fruta","description":"d","mealTag":"pequeno-almoco","prepMinutes":6,
               "ingredients":[{"ingredientId":7,"quantity":75,"unit":"g"}],"steps":["s"]},
              {"name":"Iogurte com granola","description":"d","mealTag":"pequeno-almoco","prepMinutes":4,
               "ingredients":[{"ingredientId":7,"quantity":70,"unit":"g"}],"steps":["s"]},
              {"name":"Arroz com feijao","description":"d","mealTag":"almoco","prepMinutes":25,
               "ingredients":[{"ingredientId":7,"quantity":150,"unit":"g"}],"steps":["s"]},
              {"name":"Frango grelhado com legumes","description":"d","mealTag":"almoco","prepMinutes":30,
               "ingredients":[{"ingredientId":7,"quantity":180,"unit":"g"}],"steps":["s"]},
              {"name":"Peixe assado com batata-doce","description":"d","mealTag":"almoco","prepMinutes":35,
               "ingredients":[{"ingredientId":7,"quantity":170,"unit":"g"}],"steps":["s"]},
              {"name":"Feijoada de legumes","description":"d","mealTag":"almoco","prepMinutes":40,
               "ingredients":[{"ingredientId":7,"quantity":160,"unit":"g"}],"steps":["s"]},
              {"name":"Ovos com esparguete integral","description":"d","mealTag":"almoco","prepMinutes":20,
               "ingredients":[{"ingredientId":7,"quantity":140,"unit":"g"}],"steps":["s"]},
              {"name":"Carne guisada com mandioca","description":"d","mealTag":"almoco","prepMinutes":45,
               "ingredients":[{"ingredientId":7,"quantity":190,"unit":"g"}],"steps":["s"]},
              {"name":"Sopa completa com proteina","description":"d","mealTag":"almoco","prepMinutes":30,
               "ingredients":[{"ingredientId":7,"quantity":155,"unit":"g"}],"steps":["s"]}
            ]}
            """);

        java.util.concurrent.atomic.AtomicLong nextRecipeId = new java.util.concurrent.atomic.AtomicLong(80L);
        when(recipeService.createGenerated(eq(USER_ID), anyString(), anyString(), anyString(), any(), any(), any()))
            .thenAnswer(inv -> recipeWithKcal(nextRecipeId.getAndIncrement(), 400, inv.getArgument(3)));

        service.requestGeneration(actor);

        verify(callResponseSpec, times(1)).content(); // ja suficiente na 1a tentativa -- nao gasta a 2a
        verify(recipeService, times(14)).createGenerated(eq(USER_ID), anyString(), anyString(), anyString(), any(), any(), any());
        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
    }

    @Test
    void generateAsync_promptDeSelecaoDoCatalogo_naoAutorizaRepeticaoPorCatalogoPequeno() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any())).thenReturn(List.of(recipeWithKcal(1L, 500)));

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenThrow(new RuntimeException("IA indisponivel"));

        service.requestGeneration(actor);

        var systemCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(requestSpec, org.mockito.Mockito.atLeastOnce()).system(systemCaptor.capture());
        assertThat(systemCaptor.getAllValues())
            .anyMatch(prompt -> prompt.contains("so' repete uma receita quando rigorosamente nao houver"));
        assertThat(systemCaptor.getAllValues())
            .noneMatch(prompt -> prompt.contains("repetir e aceitavel se o catalogo for pequeno"));
    }

    // ---- checker de seguranca (MealSafetyCheckerService) ---------------------

    @Test
    void generateAsync_checkerAceitaNaPrimeiraTentativa_naoTentaCorrigir() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any()))
            .thenReturn(List.of(recipeWithKcal(10L, 400), recipeWithKcal(11L, 600)));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("""
            {"days":[{"day":1,"meals":[
                {"mealSlot":"PEQUENO_ALMOCO","recipeId":10},
                {"mealSlot":"ALMOCO","recipeId":11}
            ]}]}
            """);

        service.requestGeneration(actor);

        verify(mealSafetyCheckerService, times(1)).check(any(), any());
        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
    }

    @Test
    void generateAsync_checkerRejeitaEDepoisAceitaCorrecao_regeneraUmaVezComProblemasApontados() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any()))
            .thenReturn(List.of(recipeWithKcal(10L, 400), recipeWithKcal(11L, 600)));
        when(mealPlans.findByUserIdAndStatus(USER_ID, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("""
            {"days":[{"day":1,"meals":[
                {"mealSlot":"PEQUENO_ALMOCO","recipeId":10},
                {"mealSlot":"ALMOCO","recipeId":11}
            ]}]}
            """);

        when(mealSafetyCheckerService.check(any(), any())).thenReturn(
            new MealSafetyCheckerService.CheckResult(
                false,
                List.of(new MealSafetyCheckerService.CheckIssue(1, MealSlot.ALMOCO, 11L, "contem amendoim, cliente e alergico")),
                false
            ),
            MealSafetyCheckerService.CheckResult.ok()
        );

        service.requestGeneration(actor);

        verify(mealSafetyCheckerService, times(2)).check(any(), any());
        verify(callResponseSpec, times(2)).content();
        var userCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(requestSpec, times(2)).user(userCaptor.capture());
        assertThat(userCaptor.getAllValues().get(1)).contains("amendoim");
        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
    }

    @Test
    void generateAsync_checkerRejeitaDuasVezes_marcaFailedComMealPlanUnsafe() {
        CurrentUser actor = clientUser(USER_ID);
        ClientProfile profile = completeProfile(USER_ID, 2);
        when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
        when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
        when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
        when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
        when(recipeCatalogService.eligibleForAiComposition(any(), any(), any()))
            .thenReturn(List.of(recipeWithKcal(10L, 400), recipeWithKcal(11L, 600)));

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(org.springframework.ai.chat.prompt.ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("""
            {"days":[{"day":1,"meals":[
                {"mealSlot":"PEQUENO_ALMOCO","recipeId":10},
                {"mealSlot":"ALMOCO","recipeId":11}
            ]}]}
            """);

        when(mealSafetyCheckerService.check(any(), any())).thenReturn(
            new MealSafetyCheckerService.CheckResult(
                false,
                List.of(new MealSafetyCheckerService.CheckIssue(1, MealSlot.ALMOCO, 11L, "contem amendoim, cliente e alergico")),
                false
            )
        );

        service.requestGeneration(actor);

        verify(mealSafetyCheckerService, times(2)).check(any(), any());
        assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.FAILED);
        assertThat(lastSavedGeneration().errorCode()).isEqualTo(ErrorCode.LSA032_MEAL_PLAN_UNSAFE.name());
        verify(mealPlans, never()).save(any());
    }

    // ---- fixtures -----------------------------------------------------------

    private CurrentUser clientUser(Long id) {
        return new CurrentUser(id, UUID.randomUUID(), "cliente" + id + "@example.com", Role.CLIENTE, null);
    }

    private ClientProfile completeProfile(Long userId, int mealsPerDay) {
        ClientProfile profile = new ClientProfile(userId);
        ReflectionTestUtils.setField(profile, "goal", Goal.PERDER_PESO);
        ReflectionTestUtils.setField(profile, "medicalDisclaimerAccepted", true);
        ReflectionTestUtils.setField(profile, "mealsPerDay", mealsPerDay);
        return profile;
    }

    private Recipe recipeWithKcal(long id, int kcal) {
        return recipeWithKcal(id, kcal, "almoco");
    }

    private Recipe recipeWithKcal(long id, int kcal, String mealTag) {
        Recipe recipe = new Recipe("Receita " + id, "descricao", mealTag, null, 15, 2, null, List.of());
        ReflectionTestUtils.setField(recipe, "id", id);
        recipe.publish();
        recipe.applyOverrideMacros(BigDecimal.valueOf(kcal), 25, 55, 15, 5);
        return recipe;
    }

    private Ingredient ingredientWithId(long id) {
        Ingredient ingredient = new Ingredient(
            "Ingrediente " + id,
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
        ReflectionTestUtils.setField(ingredient, "id", id);
        return ingredient;
    }

    /** Estado actual (mesma referencia) da MealGeneration criada em {@code createGeneration}. */
    private MealGeneration lastSavedGeneration() {
        return savedGeneration[0];
    }
}

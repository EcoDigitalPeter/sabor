package com.ottimizo.plans;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ottimizo.common.error.ErrorCode;
import com.ottimizo.common.error.ServiceException;
import com.ottimizo.common.security.CurrentUser;
import com.ottimizo.common.security.Role;
import com.ottimizo.profile.ClientProfile;
import com.ottimizo.profile.ClientProfileRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * BE-C04 — {@link MealPlanService}. Foco: ownership (mesmo padrao do resto
 * do pacote — recurso de outro utilizador e' sempre {@code LSA005_NOT_FOUND},
 * nunca 403) e escala das quantidades de ingredientes do
 * {@code recipe_snapshot} por {@code ClientProfile.householdSize}
 * ("pessoas em casa") em {@code getActive}/{@code getEntry}/
 * {@code setCompleted} -- o snapshot gravado nunca muda, so' a resposta.
 */
@ExtendWith(MockitoExtension.class)
class MealPlanServiceTest {

    @Mock
    private MealPlanRepository mealPlans;
    @Mock
    private MealPlanDayRepository mealPlanDays;
    @Mock
    private MealPlanEntryRepository mealPlanEntries;
    @Mock
    private MealGenerationRepository mealGenerations;
    @Mock
    private ClientProfileRepository clientProfiles;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private MealPlanService service;

    private static final Long USER_A = 1L;
    private static final Long USER_B = 2L;
    private static final Long PLAN_ID = 10L;
    private static final Long DAY_ID = 100L;

    @BeforeEach
    void setUp() {
        service = new MealPlanService(mealPlans, mealPlanDays, mealPlanEntries, mealGenerations, clientProfiles);
    }

    // ---- ownership ------------------------------------------------------------

    @Test
    void getActive_noActivePlan_throwsNotFound() {
        when(mealPlans.findByUserIdAndStatus(USER_A, MealPlanStatus.ACTIVE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getActive(clientUser(USER_A)))
            .isInstanceOf(ServiceException.class)
            .extracting("code")
            .isEqualTo(ErrorCode.LSA005_NOT_FOUND);
    }

    @Test
    void getEntry_belongsToAnotherUser_throwsNotFound_notForbidden() {
        MealPlanEntry entryOfUserA = mealPlanEntryWithIngredients(USER_A, 1000L, BigDecimal.valueOf(100));
        when(mealPlanEntries.findByIdWithOwnership(1000L)).thenReturn(Optional.of(entryOfUserA));

        assertThatThrownBy(() -> service.getEntry(1000L, clientUser(USER_B)))
            .isInstanceOf(ServiceException.class)
            .extracting("code")
            .isEqualTo(ErrorCode.LSA005_NOT_FOUND);
    }

    // ---- escala por householdSize ----------------------------------------------

    @Test
    void getEntry_scalesRecipeSnapshotIngredients_byProfileHouseholdSize() {
        MealPlanEntry entry = mealPlanEntryWithIngredients(USER_A, 1000L, BigDecimal.valueOf(100));
        when(mealPlanEntries.findByIdWithOwnership(1000L)).thenReturn(Optional.of(entry));
        when(clientProfiles.findByUserId(USER_A)).thenReturn(Optional.of(profileWithHouseholdSize(USER_A, 3)));

        MealPlanEntryResponse response = service.getEntry(1000L, clientUser(USER_A));

        assertThat(response.recipe().get("ingredients").get(0).get("quantity").asDouble()).isEqualTo(300.0);
        // gravado na entrada: sempre por 1 pessoa, nunca a quantidade ja escalada.
        assertThat(entry.recipeSnapshot().get("ingredients").get(0).get("quantity").asDouble()).isEqualTo(100.0);
    }

    @Test
    void getEntry_noProfile_defaultsToHouseholdSizeOne_leavesQuantityUnscaled() {
        MealPlanEntry entry = mealPlanEntryWithIngredients(USER_A, 1000L, BigDecimal.valueOf(100));
        when(mealPlanEntries.findByIdWithOwnership(1000L)).thenReturn(Optional.of(entry));
        when(clientProfiles.findByUserId(USER_A)).thenReturn(Optional.empty());

        MealPlanEntryResponse response = service.getEntry(1000L, clientUser(USER_A));

        assertThat(response.recipe().get("ingredients").get(0).get("quantity").asDouble()).isEqualTo(100.0);
    }

    @Test
    void setCompleted_scalesRecipeSnapshotIngredients_byProfileHouseholdSize() {
        MealPlanEntry entry = mealPlanEntryWithIngredients(USER_A, 1000L, BigDecimal.valueOf(50));
        when(mealPlanEntries.findByIdWithOwnership(1000L)).thenReturn(Optional.of(entry));
        when(clientProfiles.findByUserId(USER_A)).thenReturn(Optional.of(profileWithHouseholdSize(USER_A, 4)));

        MealPlanEntryResponse response = service.setCompleted(1000L, true, clientUser(USER_A));

        assertThat(response.completed()).isTrue();
        assertThat(response.recipe().get("ingredients").get(0).get("quantity").asDouble()).isEqualTo(200.0);
    }

    @Test
    void getActive_scalesEveryEntrysRecipeSnapshotIngredients_byProfileHouseholdSize() {
        MealPlan plan = mealPlan(USER_A, PLAN_ID);
        when(mealPlans.findByUserIdAndStatus(USER_A, MealPlanStatus.ACTIVE)).thenReturn(Optional.of(plan));
        MealPlanDay day = mealPlanDay(plan, DAY_ID);
        when(mealPlanDays.findByMealPlan_IdOrderByDateAsc(PLAN_ID)).thenReturn(List.of(day));
        MealPlanEntry entry = mealPlanEntryWithIngredients(day, 1000L, BigDecimal.valueOf(100));
        when(mealPlanEntries.findByDay_IdInOrderByIdAsc(List.of(DAY_ID))).thenReturn(List.of(entry));
        when(clientProfiles.findByUserId(USER_A)).thenReturn(Optional.of(profileWithHouseholdSize(USER_A, 2)));

        MealPlanResponse response = service.getActive(clientUser(USER_A));

        assertThat(response.days().get(0).entries().get(0).recipe().get("ingredients").get(0).get("quantity").asDouble())
            .isEqualTo(200.0);
    }

    // ---- fixtures --------------------------------------------------------

    private CurrentUser clientUser(Long id) {
        return new CurrentUser(id, UUID.randomUUID(), "cliente" + id + "@example.com", Role.CLIENTE, null);
    }

    private ClientProfile profileWithHouseholdSize(Long userId, int householdSize) {
        ClientProfile profile = new ClientProfile(userId);
        ReflectionTestUtils.setField(profile, "householdSize", householdSize);
        return profile;
    }

    private MealPlan mealPlan(Long userId, Long id) {
        MealPlan plan = new MealPlan(userId, LocalDate.of(2026, 8, 1), objectMapper.createObjectNode());
        ReflectionTestUtils.setField(plan, "id", id);
        return plan;
    }

    private MealPlanDay mealPlanDay(MealPlan plan, Long id) {
        MealPlanDay day = new MealPlanDay(
            plan, LocalDate.of(2026, 8, 1), "Sabado", BigDecimal.valueOf(1800), BigDecimal.valueOf(1800), 25, 55, 15, 5
        );
        ReflectionTestUtils.setField(day, "id", id);
        return day;
    }

    private MealPlanEntry mealPlanEntryWithIngredients(Long planOwnerId, Long entryId, BigDecimal quantity) {
        MealPlan plan = mealPlan(planOwnerId, PLAN_ID);
        MealPlanDay day = mealPlanDay(plan, DAY_ID);
        return mealPlanEntryWithIngredients(day, entryId, quantity);
    }

    private MealPlanEntry mealPlanEntryWithIngredients(MealPlanDay day, Long entryId, BigDecimal quantity) {
        ObjectNode snapshot = objectMapper.createObjectNode();
        snapshot.put("recipeId", 1);
        snapshot.put("name", "Receita actual");
        var ingredients = snapshot.putArray("ingredients");
        var ingredientNode = ingredients.addObject();
        ingredientNode.put("ingredientId", 7);
        ingredientNode.put("quantity", quantity);
        ingredientNode.put("unit", "g");
        MealPlanEntry entry = new MealPlanEntry(day, MealSlot.ALMOCO, 1L, snapshot);
        ReflectionTestUtils.setField(entry, "id", entryId);
        return entry;
    }
}

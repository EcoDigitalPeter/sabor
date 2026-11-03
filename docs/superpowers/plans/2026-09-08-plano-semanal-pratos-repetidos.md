# Plano Semanal Sem Pratos Repetidos — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Eliminar a repetição excessiva de pratos dentro da mesma semana do plano gerado por IA, sem aumentar o número de chamadas à IA além do orçamento já existente (`MAX_ATTEMPTS = 2`).

**Architecture:** `AiMealPlanService` compõe, por semana, um "pool" pequeno de receitas novas via IA (`requestWeeklyPoolFromAi`) e distribui-as pelos dias/refeições por rotação round-robin (`normalizeAssignment`). A causa raiz não é o algoritmo de rotação (que já espaça o máximo possível dado o pool disponível) — é o **tamanho do pool pedido à IA**, hoje fixo em "6 a 8 receitas no total" independentemente de quantos dias/refeições a semana tem. Com até 4 refeições/dia × 7 dias = 28 slots e só 6-8 receitas, cada prato repete-se 3 a 7 vezes por semana por construção. A correção escala o pool pedido com o número de dias, e — porque a IA pode não cumprir o pedido — valida no código se a variedade mínima foi atingida antes de aceitar o pool, guardando a melhor tentativa entre as `MAX_ATTEMPTS` chamadas em vez de aceitar cegamente a primeira resposta não-vazia (comportamento actual).

**Tech Stack:** Java 21, Spring Boot 3.5, Spring AI (`ChatClient`), JUnit 5 + Mockito + AssertJ (testes já existentes em `AiMealPlanServiceTest.java`).

**Spec:** Não há card em `docs/plano/tasks.md` para este bug — foi reportado directamente pelo utilizador ("no plano semanal há pratos repetidos"). A investigação de causa raiz está registada nesta secção de Architecture; não existe outro documento de spec a acompanhar este plano.

## Global Constraints

- Não aumentar `MAX_ATTEMPTS` (2) — orçamento de chamadas à IA por geração é uma decisão de custo já tomada (ver javadoc da classe).
- Preservar os "três níveis de fallback" documentados na classe — a geração só pode falhar por completo se o catálogo do admin estiver vazio (`LSA018_INSUFFICIENT_CATALOG`). Nenhuma mudança pode tornar mais provável falhar a geração inteira.
- Todas as alterações de produção ficam confinadas a `ottimizo/src/main/java/com/ottimizo/plans/AiMealPlanService.java`; testes em `ottimizo/src/test/java/com/ottimizo/plans/AiMealPlanServiceTest.java`.
- Comentários/javadoc no ficheiro seguem a convenção já usada no ficheiro (português sem acentuação especial, ex: "nao", "e'" para apóstrofo) — não introduzir acentos UTF-8 em strings/comentários Java.
- Não tocar em `AdHocRecipeService.java` nem no schema `WEEKLY_RECIPE_POOL_JSON_SCHEMA` — fora do âmbito deste bug (esse serviço gera uma receita avulsa, não o plano semanal).

---

## File Structure

- Modify: `ottimizo/src/main/java/com/ottimizo/plans/AiMealPlanService.java`
  - Novo campo `MAX_RECIPES_PER_MEAL_TAG` e método `minRecipesPerTag(int days)`.
  - `requestWeeklyPoolFromAi` ganha parâmetro `days`, guarda a melhor tentativa (`bestDrafts`) em vez de aceitar a primeira resposta não-vazia, e só regista sucesso quando `hasSufficientVariety` confirma o mínimo por refeição.
  - Nova função `persistDrafts` (extraída do corpo actual) e `hasSufficientVariety`/`matchesMealSlotTag` (o último reaproveitado por `matchesMealSlot`, que passa a delegar).
  - `weeklyPoolSystemPrompt` ganha parâmetros (`minPerTag`, `slotCount`) e o texto passa a pedir uma contagem escalada em vez de "6 a 8" fixo.
  - `systemPrompt()` (selecção sobre catálogo existente) deixa de autorizar repetição só por o catálogo ser pequeno.
- Modify: `ottimizo/src/test/java/com/ottimizo/plans/AiMealPlanServiceTest.java` — 4 testes novos, nenhum teste existente muda de comportamento esperado (verificado abaixo, task a task).

---

### Task 1: Pool semanal escala o pedido de receitas com o número de dias

**Files:**
- Modify: `ottimizo/src/main/java/com/ottimizo/plans/AiMealPlanService.java:108` (constantes), `:697-703` (assinatura de `requestWeeklyPoolFromAi`), `:388` e `:542` (chamadas), `:715` (chamada a `weeklyPoolSystemPrompt`), `:991-1006` (`weeklyPoolSystemPrompt`)
- Test: `ottimizo/src/test/java/com/ottimizo/plans/AiMealPlanServiceTest.java`

**Interfaces:**
- Produces: `private int minRecipesPerTag(int days)` — usado por Task 2.
- Produces: `private String weeklyPoolSystemPrompt(int minPerTag, int slotCount)` — assinatura nova (era `weeklyPoolSystemPrompt()` sem parâmetros).
- Produces: `private List<Recipe> requestWeeklyPoolFromAi(Long userId, ClientProfile profile, List<Recipe> styleReferences, List<Ingredient> eligibleIngredients, List<MealSlot> slots, int days)` — assinatura nova (acrescenta `int days`).

- [ ] **Step 1: Escrever o teste que falha — prompt deve escalar com os dias, não ficar fixo em "6 a 8"**

Adicionar em `AiMealPlanServiceTest.java`, dentro do bloco `// ---- geracao assincrona`:

```java
@Test
void generateAsync_poolSemanal_pedeVariedadeEscaladaComOsDiasDaSemana() {
    CurrentUser actor = clientUser(USER_ID);
    ClientProfile profile = completeProfile(USER_ID, 2); // PEQUENO_ALMOCO, ALMOCO -> 2 slots
    when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
    when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
    when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
    when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
    when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
    when(recipeCatalogService.eligibleFor(any(), any(), any()))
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
        .anyMatch(prompt -> prompt.contains("pelo menos 3 receitas distintas para cada uma das 2 refeicoes pedidas"));
    assertThat(systemCaptor.getAllValues())
        .noneMatch(prompt -> prompt.contains("Cria 6 a 8 receitas"));
    assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
}
```

- [ ] **Step 2: Correr o teste e confirmar que falha**

Run: `mvn -f ottimizo/pom.xml test -Dtest=AiMealPlanServiceTest#generateAsync_poolSemanal_pedeVariedadeEscaladaComOsDiasDaSemana`
Expected: FAIL — o prompt actual ainda contém `"Cria 6 a 8 receitas no total"`, não a frase escalada.

- [ ] **Step 3: Implementar — escalar o pedido com os dias**

Em `AiMealPlanService.java`, junto à constante `MAX_ATTEMPTS` (linha 108):

```java
private static final int MAX_ATTEMPTS = 2;
private static final int MAX_RECIPES_PER_MEAL_TAG = 3;
```

Adicionar o método auxiliar imediatamente antes de `requestWeeklyPoolFromAi` (antes da linha 697):

```java
/**
 * Minimo de receitas distintas pedidas por mealTag no pool semanal --
 * limitado a MAX_RECIPES_PER_MEAL_TAG para nao disparar o custo da
 * chamada a IA mesmo numa semana completa de 7 dias.
 */
private int minRecipesPerTag(int days) {
    return Math.min(days, MAX_RECIPES_PER_MEAL_TAG);
}
```

Alterar a assinatura de `requestWeeklyPoolFromAi` (linha 697-703) de:

```java
    private List<Recipe> requestWeeklyPoolFromAi(
        Long userId,
        ClientProfile profile,
        List<Recipe> styleReferences,
        List<Ingredient> eligibleIngredients,
        List<MealSlot> slots
    ) {
```

para:

```java
    private List<Recipe> requestWeeklyPoolFromAi(
        Long userId,
        ClientProfile profile,
        List<Recipe> styleReferences,
        List<Ingredient> eligibleIngredients,
        List<MealSlot> slots,
        int days
    ) {
```

Actualizar as duas chamadas existentes. Em `generateAsync` (linha 388):

```java
            List<Recipe> pool = requestWeeklyPoolFromAi(userId, profile, eligible, eligibleIngredients, slots);
```
para
```java
            List<Recipe> pool = requestWeeklyPoolFromAi(userId, profile, eligible, eligibleIngredients, slots, days);
```

Em `generateNextWeekAsync` (linha 542):

```java
            List<Recipe> pool = requestWeeklyPoolFromAi(userId, profile, eligible, eligibleIngredients, slots);
```
para
```java
            List<Recipe> pool = requestWeeklyPoolFromAi(userId, profile, eligible, eligibleIngredients, slots, batchSize);
```

Dentro do corpo de `requestWeeklyPoolFromAi`, adicionar logo a seguir ao early-return de ingredientes vazios (antes do `for (int attempt ...)`, por volta da linha 711):

```java
        int minPerTag = minRecipesPerTag(days);
```

E mudar a chamada a `weeklyPoolSystemPrompt()` (linha 715) de:

```java
                    .system(weeklyPoolSystemPrompt())
```
para
```java
                    .system(weeklyPoolSystemPrompt(minPerTag, slots.size()))
```

Por fim, reescrever `weeklyPoolSystemPrompt()` (linhas 991-1006) de:

```java
    private String weeklyPoolSystemPrompt() {
        return """
            Es um chef planeador que compoe um pool semanal pequeno de receitas novas para Mocambique.
            Cria 6 a 8 receitas no total, cobrindo as refeicoes pedidas sempre que possivel.
            Usa apenas os ingredientId da paleta de ingredientes elegiveis recebida; nunca inventes
            ingrediente, nutricao, macros nem ingredientId fora dessa lista. As receitas elegiveis
            recebidas sao apenas inspiracao de estilo e tags, nao sao para escolher por id.

            %s

            Responde APENAS com JSON, sem texto a volta, no formato:
            {"recipes":[{"name":"...","description":"...","mealTag":"almoco","prepMinutes":20,
              "ingredients":[{"ingredientId":7,"quantity":150,"unit":"g"}],
              "steps":["...","..."]}]}
            """.formatted(MEAL_COMPOSITION_RULES);
    }
```

para:

```java
    private String weeklyPoolSystemPrompt(int minPerTag, int slotCount) {
        return """
            Es um chef planeador que compoe um pool semanal de receitas novas para Mocambique.
            Cria pelo menos %d receitas distintas para cada uma das %d refeicoes pedidas (minimo de
            %d receitas no total) -- isto e' essencial para que nenhuma receita se repita mais de
            %d vezes na mesma semana. Podes criar mais do que o minimo se fizer sentido.
            Usa apenas os ingredientId da paleta de ingredientes elegiveis recebida; nunca inventes
            ingrediente, nutricao, macros nem ingredientId fora dessa lista. As receitas elegiveis
            recebidas sao apenas inspiracao de estilo e tags, nao sao para escolher por id.

            %s

            Responde APENAS com JSON, sem texto a volta, no formato:
            {"recipes":[{"name":"...","description":"...","mealTag":"almoco","prepMinutes":20,
              "ingredients":[{"ingredientId":7,"quantity":150,"unit":"g"}],
              "steps":["...","..."]}]}
            """.formatted(minPerTag, slotCount, minPerTag * slotCount, minPerTag, MEAL_COMPOSITION_RULES);
    }
```

- [ ] **Step 4: Correr o teste e confirmar que passa**

Run: `mvn -f ottimizo/pom.xml test -Dtest=AiMealPlanServiceTest#generateAsync_poolSemanal_pedeVariedadeEscaladaComOsDiasDaSemana`
Expected: PASS

- [ ] **Step 5: Correr a suite completa da classe para confirmar que nenhum teste existente quebrou**

Run: `mvn -f ottimizo/pom.xml test -Dtest=AiMealPlanServiceTest`
Expected: PASS em todos — nenhum teste existente lê o texto literal do prompt do pool, só o comportamento de distribuição, que não muda nesta task.

- [ ] **Step 6: Commit**

```bash
git add ottimizo/src/main/java/com/ottimizo/plans/AiMealPlanService.java ottimizo/src/test/java/com/ottimizo/plans/AiMealPlanServiceTest.java
git commit -m "fix(ottimizo): pool semanal de receitas escala com os dias da semana, nao fica fixo em 6-8"
```

---

### Task 2: Validar variedade mínima no código e usar a melhor tentativa (não a primeira não-vazia)

**Files:**
- Modify: `ottimizo/src/main/java/com/ottimizo/plans/AiMealPlanService.java:697-748` (corpo de `requestWeeklyPoolFromAi`), `:961-966` (`matchesMealSlot`)
- Test: `ottimizo/src/test/java/com/ottimizo/plans/AiMealPlanServiceTest.java`

**Interfaces:**
- Consumes: `minRecipesPerTag(int days)` de Task 1.
- Produces: `private boolean hasSufficientVariety(List<GeneratedRecipeDraft> drafts, List<MealSlot> slots, int minPerTag)`
- Produces: `private List<Recipe> persistDrafts(Long userId, List<GeneratedRecipeDraft> drafts)`
- Produces: `private boolean matchesMealSlotTag(String mealTag, MealSlot mealSlot)` (usado também por `matchesMealSlot`, que passa a delegar nele).

Este é o teste que prova o bug: hoje, `requestWeeklyPoolFromAi` aceita e **persiste imediatamente** a primeira resposta não-vazia da IA, mesmo que só tenha 1 receita por refeição para uma semana de 7 dias — nunca chega a ver se a tentativa seguinte seria melhor.

- [ ] **Step 1: Escrever o teste que falha — tentativa fraca nunca deve ser persistida se uma tentativa melhor existir**

```java
@Test
void generateAsync_poolNuncaAtingeVariedadeMinima_usaOMelhorConjuntoObtidoAposEsgotarTentativas() {
    CurrentUser actor = clientUser(USER_ID);
    ClientProfile profile = completeProfile(USER_ID, 2); // PEQUENO_ALMOCO, ALMOCO
    when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
    when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
    when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
    when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
    when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
    when(recipeCatalogService.eligibleFor(any(), any(), any()))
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
void generateAsync_poolComVariedadeSuficienteNaPrimeiraTentativa_naoRepeteChamadaAI() {
    CurrentUser actor = clientUser(USER_ID);
    ClientProfile profile = completeProfile(USER_ID, 2); // PEQUENO_ALMOCO, ALMOCO
    when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
    when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
    when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
    when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
    when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
    when(recipeCatalogService.eligibleFor(any(), any(), any()))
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
          {"name":"Arroz com feijao","description":"d","mealTag":"almoco","prepMinutes":25,
           "ingredients":[{"ingredientId":7,"quantity":150,"unit":"g"}],"steps":["s"]},
          {"name":"Frango grelhado com legumes","description":"d","mealTag":"almoco","prepMinutes":30,
           "ingredients":[{"ingredientId":7,"quantity":180,"unit":"g"}],"steps":["s"]},
          {"name":"Peixe assado com batata-doce","description":"d","mealTag":"almoco","prepMinutes":35,
           "ingredients":[{"ingredientId":7,"quantity":170,"unit":"g"}],"steps":["s"]}
        ]}
        """);

    java.util.concurrent.atomic.AtomicLong nextRecipeId = new java.util.concurrent.atomic.AtomicLong(80L);
    when(recipeService.createGenerated(eq(USER_ID), anyString(), anyString(), anyString(), any(), any(), any()))
        .thenAnswer(inv -> recipeWithKcal(nextRecipeId.getAndIncrement(), 400, inv.getArgument(3)));

    service.requestGeneration(actor);

    verify(callResponseSpec, times(1)).content(); // ja suficiente na 1a tentativa -- nao gasta a 2a
    verify(recipeService, times(6)).createGenerated(eq(USER_ID), anyString(), anyString(), anyString(), any(), any(), any());
    assertThat(lastSavedGeneration().status()).isEqualTo(MealGenerationStatus.READY);
}
```

- [ ] **Step 2: Correr os dois testes e confirmar que falham**

Run: `mvn -f ottimizo/pom.xml test -Dtest=AiMealPlanServiceTest#generateAsync_poolNuncaAtingeVariedadeMinima_usaOMelhorConjuntoObtidoAposEsgotarTentativas+generateAsync_poolComVariedadeSuficienteNaPrimeiraTentativa_naoRepeteChamadaAI`
Expected: FAIL no primeiro teste — código actual aceita a `tentativaFraca` (1 receita) na 1ª tentativa e nunca chama `content()` uma segunda vez, então `verify(callResponseSpec, times(2))` falha e `recipeService` só é chamado 1 vez, não 3.

- [ ] **Step 3: Implementar — validar variedade e guardar a melhor tentativa**

Reescrever o corpo de `requestWeeklyPoolFromAi` (linhas 704-748, mantendo a assinatura já alterada na Task 1) de:

```java
        Set<Long> eligibleIngredientIds = eligibleIngredients.stream()
            .map(Ingredient::id)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (eligibleIngredientIds.isEmpty()) {
            log.warn("Geracao de plano: sem ingredientes elegiveis para compor pool semanal, a usar catalogo publicado");
            return List.of();
        }

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                String answer = chatClient.prompt()
                    .system(weeklyPoolSystemPrompt(minPerTag, slots.size()))
                    .user(weeklyPoolUserPrompt(profile, styleReferences, eligibleIngredients, slots))
                    .options(weeklyPoolResponseOptions())
                    .call()
                    .content();
                JsonNode parsed = objectMapper.readTree(answer);
                List<GeneratedRecipeDraft> drafts = parseGeneratedPool(parsed, eligibleIngredientIds);
                if (!drafts.isEmpty()) {
                    List<Recipe> generated = drafts.stream()
                        .map(draft -> recipeService.createGenerated(
                            userId,
                            draft.name(),
                            draft.description(),
                            draft.mealTag(),
                            draft.prepMinutes(),
                            draft.ingredients(),
                            draft.steps()
                        ))
                        .toList();
                    log.info("Geracao de plano: IA compos pool semanal com {} receitas na tentativa {}/{}",
                        generated.size(), attempt, MAX_ATTEMPTS);
                    return generated;
                }
                log.warn("Geracao de plano: tentativa {}/{} devolveu pool invalido ou ingredientes fora da paleta: {}",
                    attempt, MAX_ATTEMPTS, answer);
            } catch (Exception ex) {
                log.warn("Geracao de plano: tentativa {}/{} de composicao do pool semanal falhou: {}",
                    attempt, MAX_ATTEMPTS, ex.toString(), ex);
            }
        }

        log.warn("Geracao de plano: pool semanal nao foi composto, a usar fallback do catalogo publicado");
        return List.of();
```

para:

```java
        Set<Long> eligibleIngredientIds = eligibleIngredients.stream()
            .map(Ingredient::id)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (eligibleIngredientIds.isEmpty()) {
            log.warn("Geracao de plano: sem ingredientes elegiveis para compor pool semanal, a usar catalogo publicado");
            return List.of();
        }

        int minPerTag = minRecipesPerTag(days);
        List<GeneratedRecipeDraft> bestDrafts = List.of();

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                String answer = chatClient.prompt()
                    .system(weeklyPoolSystemPrompt(minPerTag, slots.size()))
                    .user(weeklyPoolUserPrompt(profile, styleReferences, eligibleIngredients, slots))
                    .options(weeklyPoolResponseOptions())
                    .call()
                    .content();
                JsonNode parsed = objectMapper.readTree(answer);
                List<GeneratedRecipeDraft> drafts = parseGeneratedPool(parsed, eligibleIngredientIds);
                if (drafts.size() > bestDrafts.size()) {
                    bestDrafts = drafts;
                }
                if (!drafts.isEmpty() && hasSufficientVariety(drafts, slots, minPerTag)) {
                    log.info("Geracao de plano: IA compos pool semanal com variedade suficiente ({} receitas) na tentativa {}/{}",
                        drafts.size(), attempt, MAX_ATTEMPTS);
                    return persistDrafts(userId, drafts);
                }
                log.warn("Geracao de plano: tentativa {}/{} devolveu pool sem variedade minima ({} por refeicao): {}",
                    attempt, MAX_ATTEMPTS, minPerTag, answer);
            } catch (Exception ex) {
                log.warn("Geracao de plano: tentativa {}/{} de composicao do pool semanal falhou: {}",
                    attempt, MAX_ATTEMPTS, ex.toString(), ex);
            }
        }

        if (!bestDrafts.isEmpty()) {
            log.warn("Geracao de plano: pool semanal nao atingiu variedade minima ({} por refeicao) apos {} tentativas, "
                    + "a usar o melhor conjunto obtido ({} receitas)",
                minPerTag, MAX_ATTEMPTS, bestDrafts.size());
            return persistDrafts(userId, bestDrafts);
        }

        log.warn("Geracao de plano: pool semanal nao foi composto, a usar fallback do catalogo publicado");
        return List.of();
```

Nota: remover a linha `int minPerTag = minRecipesPerTag(days);` que a Task 1 tinha colocado a seguir ao early-return de ingredientes — ela passa a fazer parte do bloco acima (mesmo sitio, sem duplicar).

Adicionar os dois novos métodos privados logo a seguir a `requestWeeklyPoolFromAi` (antes de `requestAssignmentFromAiOrFallback`):

```java
    private List<Recipe> persistDrafts(Long userId, List<GeneratedRecipeDraft> drafts) {
        return drafts.stream()
            .map(draft -> recipeService.createGenerated(
                userId,
                draft.name(),
                draft.description(),
                draft.mealTag(),
                draft.prepMinutes(),
                draft.ingredients(),
                draft.steps()
            ))
            .toList();
    }

    /**
     * Verdadeiro so' se, para CADA slot pedido, existirem pelo menos
     * minPerTag receitas no pool cujo mealTag corresponda a esse slot --
     * garante que normalizeAssignment tera' opcoes suficientes para nao
     * repetir a mesma receita mais de minPerTag vezes nessa refeicao.
     */
    private boolean hasSufficientVariety(List<GeneratedRecipeDraft> drafts, List<MealSlot> slots, int minPerTag) {
        Map<MealSlot, Long> countBySlot = new HashMap<>();
        for (GeneratedRecipeDraft draft : drafts) {
            for (MealSlot slot : slots) {
                if (matchesMealSlotTag(draft.mealTag(), slot)) {
                    countBySlot.merge(slot, 1L, Long::sum);
                }
            }
        }
        return slots.stream().allMatch(slot -> countBySlot.getOrDefault(slot, 0L) >= minPerTag);
    }
```

Por fim, refactorizar `matchesMealSlot` (linhas 961-966) para reaproveitar a mesma normalizacao usada por `hasSufficientVariety`, de:

```java
    private boolean matchesMealSlot(Recipe recipe, MealSlot mealSlot) {
        if (mealSlot == null || recipe.mealTag() == null) {
            return false;
        }
        return normalizeForMealSlotMatch(recipe.mealTag()).equals(normalizeForMealSlotMatch(mealSlot.name()));
    }
```

para:

```java
    private boolean matchesMealSlot(Recipe recipe, MealSlot mealSlot) {
        return matchesMealSlotTag(recipe.mealTag(), mealSlot);
    }

    private boolean matchesMealSlotTag(String mealTag, MealSlot mealSlot) {
        if (mealSlot == null || mealTag == null) {
            return false;
        }
        return normalizeForMealSlotMatch(mealTag).equals(normalizeForMealSlotMatch(mealSlot.name()));
    }
```

- [ ] **Step 4: Correr os dois testes novos e confirmar que passam**

Run: `mvn -f ottimizo/pom.xml test -Dtest=AiMealPlanServiceTest#generateAsync_poolNuncaAtingeVariedadeMinima_usaOMelhorConjuntoObtidoAposEsgotarTentativas+generateAsync_poolComVariedadeSuficienteNaPrimeiraTentativa_naoRepeteChamadaAI`
Expected: PASS

- [ ] **Step 5: Correr a suite completa da classe**

Run: `mvn -f ottimizo/pom.xml test -Dtest=AiMealPlanServiceTest`
Expected: PASS em todos, incluindo `generateAsync_poolSemanalGeradoComSucesso_distribuiReceitasGeradasPorMealTag` — esse teste fornece só 1 receita por tag (insuficiente para o novo minimo de 3), então o pool passa a ser aceite como "melhor tentativa" ao fim de `MAX_ATTEMPTS`, com o mesmo resultado final (recipeId 80 no pequeno-almoco, 81 no almoco) porque `chatClient` devolve sempre a mesma resposta em cada tentativa — o teste não verifica quantas vezes `content()` é chamado, só o resultado final da distribuição, que não muda.

- [ ] **Step 6: Commit**

```bash
git add ottimizo/src/main/java/com/ottimizo/plans/AiMealPlanService.java ottimizo/src/test/java/com/ottimizo/plans/AiMealPlanServiceTest.java
git commit -m "fix(ottimizo): pool semanal valida variedade minima e usa a melhor tentativa, nao a primeira nao-vazia"
```

---

### Task 3: Deixar de autorizar repetição "porque o catálogo é pequeno" no prompt de selecção

**Files:**
- Modify: `ottimizo/src/main/java/com/ottimizo/plans/AiMealPlanService.java:973-989` (`systemPrompt`)
- Test: `ottimizo/src/test/java/com/ottimizo/plans/AiMealPlanServiceTest.java`

Este prompt só entra em jogo quando o pool semanal (Tasks 1-2) falha por completo (sem ingredientes elegíveis) e a geração cai para o nível 2 do fallback — escolher `recipeId` do catálogo já publicado. Hoje o texto diz explicitamente à IA que "repetir e aceitavel se o catalogo for pequeno", o que remove qualquer pressão para variar quando há alternativas.

**Interfaces:**
- Nenhuma interface nova — só o texto devolvido por `systemPrompt()`.

- [ ] **Step 1: Escrever o teste que falha**

```java
@Test
void generateAsync_promptDeSelecaoDoCatalogo_naoAutorizaRepeticaoPorCatalogoPequeno() {
    CurrentUser actor = clientUser(USER_ID);
    ClientProfile profile = completeProfile(USER_ID, 2);
    when(clientProfiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile));
    when(mealGenerations.existsByUserIdAndKindAndStatus(any(), any(), any())).thenReturn(false);
    when(mealGenerations.countByUserIdAndKindAndCreatedAtGreaterThanEqual(any(), any(), any())).thenReturn(0L);
    when(mealFeedbackService.likedRecipeIds(USER_ID)).thenReturn(Set.of());
    when(mealFeedbackService.dislikedRecipeIds(USER_ID)).thenReturn(Set.of());
    when(recipeCatalogService.eligibleFor(any(), any(), any())).thenReturn(List.of(recipeWithKcal(1L, 500)));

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
```

- [ ] **Step 2: Correr o teste e confirmar que falha**

Run: `mvn -f ottimizo/pom.xml test -Dtest=AiMealPlanServiceTest#generateAsync_promptDeSelecaoDoCatalogo_naoAutorizaRepeticaoPorCatalogoPequeno`
Expected: FAIL — o prompt actual ainda contém a frase antiga.

- [ ] **Step 3: Implementar**

Em `systemPrompt()` (linha 981), mudar:

```java
            Varia as escolhas ao longo do mes sempre que possivel; repetir e aceitavel se o catalogo for pequeno.
```

para:

```java
            Varia as escolhas ao longo do mes; so' repete uma receita quando rigorosamente nao houver outra
            alternativa elegivel compativel com essa refeicao.
```

- [ ] **Step 4: Correr o teste e confirmar que passa**

Run: `mvn -f ottimizo/pom.xml test -Dtest=AiMealPlanServiceTest#generateAsync_promptDeSelecaoDoCatalogo_naoAutorizaRepeticaoPorCatalogoPequeno`
Expected: PASS

- [ ] **Step 5: Correr a suite completa do módulo `plans` para confirmar que nada mais quebrou**

Run: `mvn -f ottimizo/pom.xml test -Dtest=com.ottimizo.plans.*Test`
Expected: PASS em todos.

- [ ] **Step 6: Commit**

```bash
git add ottimizo/src/main/java/com/ottimizo/plans/AiMealPlanService.java ottimizo/src/test/java/com/ottimizo/plans/AiMealPlanServiceTest.java
git commit -m "fix(ottimizo): prompt de selecao do catalogo deixa de autorizar repeticao por catalogo pequeno"
```

---

## Fora de âmbito (mencionar ao utilizador, não implementar aqui)

- **Repetição entre semanas do mesmo mês** (`generateNextWeekAsync`/`appendWeek`): cada semana gera o seu próprio pool do zero, sem excluir receitas já usadas nas semanas anteriores do mesmo plano. Se o utilizador também notar o mesmo prato a repetir-se de uma semana para a seguinte (não só dentro da mesma semana), é um bug relacionado mas distinto, que exigiria passar a lista de `recipeId`s já usados no plano para `requestWeeklyPoolFromAi`/`eligibleFor` — não coberto por este plano.
- **`AdHocRecipeService`** (pedido avulso de receita única): usa as mesmas `MEAL_COMPOSITION_RULES` mas não gera plano semanal, não sofre do bug de rotação — fora de âmbito.

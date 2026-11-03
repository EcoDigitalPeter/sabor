# Lista de Compras Gerada por IA — Análise e Plano de Implementação

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Analisar como a lista de compras ("rancho") do cliente seria diferente se fosse gerada por IA em vez do mecanismo determinístico actual, tendo em conta o perfil de cada cliente (`ClientProfile`), e propor um plano de implementação concreto para a parte dessa análise que se justifica — sem forçar IA onde a lógica determinística já é a escolha certa.

**Contexto do pedido:** Pergunta directa do utilizador (Peter) nesta conversa — "se a lista de compras ('lista do rancho') fosse a IA a gerar, como seria essa lógica, tendo em conta o perfil de cada utilizador? Faz essa análise e um plano de implementação." Este documento não implementa nada — é a análise + o plano para uma sessão futura de implementação.

---

## Parte 1 — Estado actual (verificado no código, não nos documentos)

Um comentário desactualizado em `MealPlanSwapService.java:101` ainda diz *"ShoppingList/ShoppingListService ainda nao existem nesta branch"* — falso. O histórico de commits confirma que a funcionalidade já existe e evoluiu por três cartões:

- `7ead0d5` — **BE-C06**: `ShoppingList`/`ShoppingListItem`, agregação por plano, item manual.
- `30bb4bf` / `112ea17` — normalização da categoria do ingrediente + unidades de compra (pacote).

### Como a lista é construída hoje

`ShoppingListService.rebuildForPlan(planId)` (`ottimizo/src/main/java/com/ottimizo/plans/ShoppingListService.java`) é **inteiramente determinístico**, chamado em todo `GET /me/shopping-list` (idempotente, por desenho — ver o Javadoc do próprio método):

1. Lê todos os `MealPlanDay`/`MealPlanEntry` do plano → `Recipe` → `RecipeIngredient` (nunca do `recipe_snapshot` jsonb — a fonte de verdade é sempre o catálogo, mesmo princípio "anti-alucinação" já usado no resto do domínio).
2. Agrega por `ingredientId + unidade canónica` (`canonicalUnit`: só `kg/g→g` e `l/ml→ml` colapsam; qualquer outra unidade fica tal e qual).
3. Escala a quantidade por `ClientProfile.householdSize` (nº de pessoas em casa, default 1).
4. Estima o custo por `Ingredient.referencePriceMt()` — só quando a unidade da linha e a `baseUnit` do ingrediente são da mesma família; senão o item fica sem custo e a lista assinala `costIsPartial`.
5. Arredonda a embalagem: se o ingrediente tiver `purchaseUnitLabel`/`unitsPerPackage` (V015) e a unidade do item bater com a `baseUnit`, calcula `packagesToBuy = ceil(quantidade / unitsPerPackage)` — ex. "1051 g de arroz" vira "aprox. 2x saco de 1kg".
6. Preserva `checked`/`haveQuantity`/`id` dos itens `PLANO` cuja chave (`ingredientId|unit`) continua a existir entre regenerações; nunca toca em itens `MANUAL` (adicionados à mão pelo cliente, `POST /me/shopping-list/items`).

O frontend (`levesabor-web/src/components/plan/ShoppingGroup.tsx`, `ShoppingSummary.tsx`, `useShoppingList.ts`) consome isto tal e qual: agrupa por `category` (taxonomia fechada de 6 valores, V014: `CEREAIS_E_FARINHAS`, `PROTEINA`, `VEGETAIS_E_FOLHAS`, `LEGUMINOSAS`, `TEMPEROS_E_OLEOS`, `OUTROS`), mostra progresso/custo antes-depois (FE-R01/FE-Y07), e tem fila offline de toggles com sync (FE-C08).

### Achados relevantes para esta análise

- **`ClientProfile.budgetBand`** (`BAIXO`/`MEDIO`/`CONFORTAVEL`) está no perfil desde sempre mas **não é lido em lado nenhum** do domínio `plans`/`catalog` — nem na geração do plano, nem na lista de compras. É um sinal capturado e nunca usado; é o candidato mais óbvio a valor real de IA nesta funcionalidade.
- **Alergias/exclusões/condição de saúde já estão garantidas a montante**: os ingredientes que aparecem na lista só lá chegam porque vieram de receitas já filtradas por `RecipeCatalogService.eligibleFor` (filtro duro de glúten para `DOENCA_CELIACA` + exclusão por nome exacto de `allergies`/`foodExclusions`). Isto é importante para o desenho abaixo: **a lista de compras em si não precisa de reaplicar esse filtro para os itens que já lá estão** — só precisaria de o fazer para ingredientes *novos* que uma camada de IA viesse a introduzir (ex. uma sugestão de substituição), que é exactamente o ponto onde este plano reaplica esse mesmo filtro.
- **O arredondamento de embalagem (V015) já resolve o problema de "quantidade não compra-se a granel"** de forma determinística e exacta (divisão inteira, sem margem para alucinação). Não há valor de IA aqui — é aritmética, não julgamento.
- **A categorização (V014) também já é determinística e fechada** — o frontend depende do vocabulário fechado (`CategoryIcon.tsx`); abrir isto a uma IA geraria categorias inconsistentes que quebrariam a UI. Sem valor de IA aqui também.
- **A lista agrega SEMPRE o plano inteiro, nunca só a semana corrente**: `aggregateIngredients` lê `mealPlanDays.findByMealPlan_IdOrderByDateAsc(planId)` sem filtro de data nem de `completed`. Como o plano passou a ser mensal e gerado por semanas sucessivas (`daysGenerated`, V010), a lista cresce cumulativamente ao longo do mês em vez de reflectir só "o que falta comprar agora". O comentário em `fixtures.ts:821` sobre "reduzido de 3 para 1 ao passar de plano semanal para mensal" refere-se ao **limite diário de gerações de plano**, não a este comportamento — são coisas distintas, e este achado é uma pista falsa parcial em relação ao que o pedido original sugeria. É um gap real, mas **é um bug de filtro de datas, resolúvel com uma query determinística** (`WHERE date BETWEEN hoje E fim-da-semana-corrente`, ou excluir dias cujas entradas estejam todas `completed`) — não uma oportunidade de IA. Fica registado aqui como achado, não como parte do âmbito deste plano (ver "Fora de âmbito" abaixo); recomenda-se um cartão à parte.

---

## Parte 2 — O que IA acrescentaria (e o que não)

A pergunta original enquadra-se como "e se a IA gerasse a lista". A resposta honesta, depois de ler o código: **substituir a agregação inteira por uma chamada a IA seria um passo atrás**, não um avanço — somar quantidades de receitas reais e converter unidades é aritmética exacta; é precisamente o tipo de tarefa que este código já trata com o mesmo princípio "anti-alucinação" usado em `AiMealPlanService`/`AdHocRecipeService` (nunca deixar a IA inventar um número que devia vir do catálogo). Pedir a um LLM para somar `250g + 300g + 1.2kg` é estritamente pior: mais lento, mais caro, e com risco novo de erro que a soma determinística não tem.

O valor real de "IA + perfil do cliente" nesta funcionalidade está noutro sítio: **decisões de julgamento sobre o que já está na lista**, não a construção da lista em si. Concretamente:

### Proposta: sugestões de substituição sensíveis ao orçamento (`budgetBand`)

Para clientes com `budgetBand = BAIXO` ou `MEDIO`, uma camada de IA opcional (accionada pelo cliente, não automática) analisa os itens mais caros da lista activa e sugere substitutos mais baratos dentro da mesma categoria e família de unidade — ex. "Bife de vaca (PROTEINA, 450 MT/kg) → Peito de frango (PROTEINA, 220 MT/kg), poupança estimada de 180 MT". O cliente vê a sugestão, decide aceitar ou não; nada muda sem acção explícita.

Isto é o primeiro uso real de `budgetBand` em todo o backend — hoje é um campo morto.

**Porque é que isto exige IA e não é só mais uma query determinística:** encontrar "o ingrediente mais barato da mesma categoria" é trivial em SQL, mas não é isso que se quer — substituir bife por frango é uma substituição sensata; substituir bife por leite em pó (mais barato, mesma categoria `PROTEINA` na taxonomia larga de 6 valores) não é. A escolha de *qual* substituto faz sentido culinariamente (mesmo papel na refeição, não só mesmo balde de categoria) é precisamente o tipo de julgamento que uma regra fixa não capta bem com só 6 categorias — e é limitado, grounded e de baixo risco quando a IA só escolhe entre uma paleta real fornecida no prompt (nunca inventa um ingrediente).

**O que é deliberadamente excluído desta proposta (e porquê):**

| Ideia considerada | Decisão | Porquê |
|---|---|---|
| IA gera as quantidades/agregação | Não | Aritmética exacta já resolvida; IA só pioraria (custo, latência, risco de erro numérico) |
| IA decide o arredondamento de embalagem | Não | V015 já resolve com divisão inteira exacta |
| IA decide a categoria/agrupamento visual | Não | Taxonomia fechada de 6 valores, o frontend depende dela; abrir isto quebraria a UI |
| IA corrige a "lista cresce o mês todo" (achado acima) | Não, nesta proposta | É um bug de filtro de datas — determinístico, cartão à parte |
| IA detecta itens `MANUAL` duplicados de itens `PLANO` (ex. cliente escreve "arroz" já havendo "Arroz branco parboilizado" da agregação) | Fase 2, não crítico | Correspondência aproximada de string (ex. `contains`/normalização) provavelmente apanha a maioria dos casos sem custo de chamada a IA; só vale a pena revisitar com IA se o determinístico se mostrar insuficiente na prática |
| Segundo passo "checker" de IA (padrão que está a ser introduzido agora em `AiMealPlanService` para segurança de saúde/alergia) | Não é necessário aqui | Esse checker existe porque a IA decide algo com risco de segurança (o que o cliente come). Aqui a IA só sugere, nunca aplica sozinha, e cada sugestão é validada contra um catálogo grounded (id real, categoria certa, família de unidade certa, e re-passada pelo mesmo filtro de glúten/alergia que `RecipeCatalogService` já aplica às receitas) antes de chegar ao cliente — a validação de ids "é" o checker, ao nível de uma sugestão individual descartável, não de uma chamada extra à IA |

---

## Parte 3 — Desenho técnico

### Decisões tomadas neste plano (podes redireccionar antes de despachar)

| Decisão | Escolha | Porquê |
|---|---|---|
| Síncrono vs assíncrono | **Síncrono** (`POST` bloqueia até responder) | Uma chamada pequena e pontual (não um plano de mês inteiro) — mesmo racional já usado em `AiPromptService.draft()` e `RecipeImageService.generate()`: baixo volume, accionado pelo cliente, poucos segundos aceitáveis. Não justifica a infra de polling (`MealGeneration`/`AdHocRecipeRequest`). |
| Auto-injecção `self`/`@Async` | **Não é necessária** | Só existe em `AiMealPlanService`/`AdHocRecipeService` por causa do disparo `@Async` + persistência transaccional a partir de dentro desse método assíncrono. Sem `@Async` aqui, o proxy Spring normal já basta — nenhuma auto-referência a construir. |
| Quando NÃO chamar a IA | `budgetBand == null ou CONFORTAVEL` → devolve lista vazia sem tocar no `ChatClient` | Controlo de custo: se o cliente não está preocupado com orçamento, a sugestão não tem valor — mesmo espírito dos limites diários (`dailyLimit`) já usados em `AiMealPlanService`/`AdHocRecipeService`. |
| Só itens com custo conhecido | Ignora itens com `estimatedCostMt == null` (já assinalados `costIsPartial`) | Não há preço de referência para comparar — não há "poupança" para calcular. |
| Candidatos restritos à mesma categoria + mesma família de unidade do item original | Sim, sempre | Mantém a substituição culinariamente plausível (mesmo papel na refeição) e torna a troca de quantidade trivial (não há conversão de unidades a inventar). |
| Substituto tem de passar pelo mesmo filtro duro de `RecipeCatalogService` (glúten/alergia/exclusão) | Sim | A substituição introduz um ingrediente que **nunca** passou pelo filtro de segurança da receita original — sem isto, seria a única fissura no princípio "tudo o que chega ao cliente já foi filtrado por perfil". |
| Persistência da substituição escolhida | Nova tabela `shopping_list_substitutions`, aplicada em cada `rebuildForPlan` | `rebuildForPlan` corre em todo `GET` e reconstrói os itens `PLANO` a partir do zero — sem persistir a escolha, a substituição desaparecia no próximo carregamento da página (achado importante, ver Task 3 abaixo). |
| Nova chave de correspondência entre regenerações | `ShoppingListItem.sourceIngredientId` (novo campo, não muda nunca) | `rebuildForPlan` hoje usa `ingredientId + unit` como chave para preservar `checked`/`haveQuantity` entre regenerações (`keyOf`). Se `ingredientId` passar a reflectir o *substituto* em vez do ingrediente de origem da receita, essa chave deixa de bater com o novo cálculo de agregação (que continua a partir do ingrediente real da receita) e a substituição perder-se-ia a preservação de `checked`/`haveQuantity` no ciclo seguinte. `sourceIngredientId` guarda sempre a identidade "verdadeira" (a que vem da receita); `ingredientId`/`ingredientName`/`category`/`estimatedCostMt` reflectem o que está a ser mostrado (original ou substituto). |
| Duplicação de `canonicalUnit`/`unitFactor`/`ingredientPrompt` em vez de extrair uma classe partilhada | Duplicar | Mesmo padrão já estabelecido: `AiMealPlanService` e `AdHocRecipeService` já duplicam `ingredientPrompt`/`recipePrompt`/`normalizeForMealSlotMatch` em vez de partilhar uma base comum. Extrair só faria sentido com um terceiro consumidor real. |
| Novo `PromptKey` + migração de conteúdo editável pelo admin | Sim, `SHOPPING_SUBSTITUTION_SYSTEM` | Consistente com `WEEKLY_POOL_SYSTEM`/`ADHOC_SYSTEM` — todo o texto de sistema de IA deste projecto é editável pelo admin via `ai_prompts`, não hardcoded. |

### Ficheiros

**Migração:**
- Create: `ottimizo/src/main/resources/db/migration/V017__shopping_list_substitutions.sql`
  - `alter table shopping_list_items add column source_ingredient_id bigint references ingredients(id)` + backfill (`update shopping_list_items set source_ingredient_id = ingredient_id where origin = 'PLANO'`).
  - `create table shopping_list_substitutions (shopping_list_id bigint not null references shopping_lists(id) on delete cascade, original_ingredient_id bigint not null references ingredients(id), substitute_ingredient_id bigint not null references ingredients(id), created_at timestamptz not null default now(), primary key (shopping_list_id, original_ingredient_id))`.
  - `create table shopping_suggestion_requests (id bigint generated always as identity primary key, user_id bigint not null references users(id), created_at timestamptz not null default now())` — só para o contador do limite diário, mesmo padrão de `meal_generations`/`ad_hoc_recipe_requests`.
  - `insert into ai_prompts (prompt_key, content) values ('SHOPPING_SUBSTITUTION_SYSTEM', $prompt$...$prompt$)`.

**Backend — novo:**
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingListSubstitution.java` (entidade)
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingListSubstitutionRepository.java`
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingSuggestionRequest.java` (entidade, só para contagem diária)
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingSuggestionRequestRepository.java`
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingSuggestionService.java`
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingSubstitutionSuggestionResponse.java` (DTO)
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ApplySubstitutionRequest.java` (DTO)
- Create: `ottimizo/src/test/java/com/ottimizo/plans/ShoppingSuggestionServiceTest.java`

**Backend — a modificar (fora do âmbito desta sessão de planeamento, mas não bloqueados por ela):**
- `ottimizo/src/main/java/com/ottimizo/plans/ShoppingListItem.java` — campo `sourceIngredientId` + getter.
- `ottimizo/src/main/java/com/ottimizo/plans/ShoppingListService.java` — `keyOf`/`rebuildForPlan` passam a usar `sourceIngredientId`; aplicar substituição activa antes de `applyRebuildValues`.
- `ottimizo/src/main/java/com/ottimizo/plans/ShoppingListController.java` — três endpoints novos (abaixo).
- `ottimizo/src/main/java/com/ottimizo/plans/PromptKey.java` — novo valor `SHOPPING_SUBSTITUTION_SYSTEM`.
- `ottimizo/src/main/java/com/ottimizo/plans/AiPromptService.java` — `siblingContext`/`validateFormat` precisam de um novo `case` para o `switch` exaustivo sobre `PromptKey` não deixar de compilar.
- `ottimizo/src/main/java/com/ottimizo/common/error/ErrorCode.java` — novo código de limite diário (ver Task 4).

> Nota: `ShoppingListService.java`/`ShoppingListItem.java`/`ShoppingListController.java`/`PromptKey.java`/`AiPromptService.java`/`ErrorCode.java` não foram tocados durante esta sessão de análise (alguns deles têm trabalho concorrente activo noutra frente, nomeadamente `AiPromptService`/`PromptKey`/`ErrorCode`) — as mudanças acima ficam descritas ao nível de intenção/local exacto para quem pegar neste plano depois, sem qualquer edição já feita.

**Frontend (Fase 2, depois do backend estar validado manualmente):**
- Modify: `levesabor-web/src/hooks/useShoppingList.ts` — `useShoppingSuggestions()`/`useApplySubstitution()`.
- Modify: `levesabor-web/src/components/plan/ShoppingItemRow.tsx` — badge/CTA "Sugestão de poupança" quando existir.
- Regenerar `levesabor-web/src/types/api.d.ts` (`npm run gen:types`) a partir do novo OpenAPI.

---

### Task 1 — Migração V017

**Files:** `ottimizo/src/main/resources/db/migration/V017__shopping_list_substitutions.sql`

- [ ] **Step 1: Escrever a migração**

```sql
-- V017: substituicoes sugeridas por IA na lista de compras (sensiveis a
-- budgetBand), campo de correspondencia estavel entre regeneracoes, e
-- contador do limite diario de pedidos de sugestao.

alter table shopping_list_items
    add column source_ingredient_id bigint references ingredients(id);

update shopping_list_items
set source_ingredient_id = ingredient_id
where origin = 'PLANO' and ingredient_id is not null;

create table shopping_list_substitutions (
    shopping_list_id bigint not null references shopping_lists(id) on delete cascade,
    original_ingredient_id bigint not null references ingredients(id),
    substitute_ingredient_id bigint not null references ingredients(id),
    created_at timestamptz not null default now(),
    primary key (shopping_list_id, original_ingredient_id)
);

create table shopping_suggestion_requests (
    id bigint generated always as identity primary key,
    user_id bigint not null references users(id),
    created_at timestamptz not null default now()
);

create index ix_shopping_suggestion_requests_user_created
    on shopping_suggestion_requests (user_id, created_at desc);

insert into ai_prompts (prompt_key, content) values
('SHOPPING_SUBSTITUTION_SYSTEM', $prompt$
Es um assistente de compras que sugere trocas mais baratas na lista de rancho
de um cliente em Mocambique, respeitando o seu orcamento.
Para cada ingrediente da lista que recebes, decide se existe, na paleta de
candidatos elegiveis fornecida para essa MESMA categoria, um substituto que
faca sentido culinariamente (mesmo papel na refeicao -- ex. outra fonte de
proteina por uma fonte de proteina, nao troques um tempero por um cereal) e
que seja claramente mais barato por unidade.
Usa apenas ingredientId da paleta de candidatos recebida para essa linha;
nunca inventes ingrediente nem preco. Se nenhum candidato fizer sentido para
uma linha, simplesmente nao incluas essa linha na resposta -- nao inventes
uma troca fraca so para preencher.
A razao de cada sugestao deve ser uma frase curta em portugues, explicando em
que e' parecido (ex. "Mesma fonte de proteina, mais barato por quilo").

%s

Responde APENAS com JSON, sem texto a volta, no formato:
{"suggestions":[
  {"originalIngredientId":12,"suggestedIngredientId":34,"reason":"..."}
]}
$prompt$);
```

O placeholder `%s` recebe, em tempo de execução, a lista de linhas elegíveis
para essa chamada (id original + candidatos por categoria) — mesma técnica
de interpolação já usada em `WEEKLY_POOL_SYSTEM`/`ADHOC_SYSTEM`.

- [ ] **Step 2: Arrancar o backend e confirmar a migração**

```bash
cd ottimizo && mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

Log esperado: `Migrating schema "public" to version "017 - shopping list substitutions"`.

- [ ] **Step 3: Commit**

```bash
git add ottimizo/src/main/resources/db/migration/V017__shopping_list_substitutions.sql
git commit -m "feat(ottimizo): migracao para substituicoes de IA na lista de compras (V017)"
```

---

### Task 2 — Entidades e repositórios novos

**Files:**
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingListSubstitution.java`
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingListSubstitutionRepository.java`
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingSuggestionRequest.java`
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingSuggestionRequestRepository.java`

- [ ] **Step 1: `ShoppingListSubstitution`** — entidade com chave composta (`@IdClass` ou `@EmbeddedId` sobre `shoppingListId`+`originalIngredientId`, seguindo o padrão JPA já usado no projecto para chaves simples — confirmar se existe precedente de chave composta no código antes de escolher `@IdClass` vs `@EmbeddedId`; se não houver, `@IdClass` costuma pedir menos código de suporte).

```java
public Long substituteIngredientId();
public Long originalIngredientId();
public Long shoppingListId();
```

- [ ] **Step 2: `ShoppingListSubstitutionRepository`**

```java
Optional<ShoppingListSubstitution> findByShoppingListIdAndOriginalIngredientId(Long shoppingListId, Long originalIngredientId);
List<ShoppingListSubstitution> findByShoppingListId(Long shoppingListId);
void deleteByShoppingListIdAndOriginalIngredientId(Long shoppingListId, Long originalIngredientId);
```

- [ ] **Step 3: `ShoppingSuggestionRequest`** — mesmo desenho mínimo de `AdHocRecipeRequest`, mas só com `userId`/`createdAt` (não precisa de estado `GENERATING`/`READY` porque é síncrono).

- [ ] **Step 4: `ShoppingSuggestionRequestRepository`**

```java
long countByUserIdAndCreatedAtGreaterThanEqual(Long userId, OffsetDateTime since);
```

- [ ] **Step 5: Compilar e commit**

```bash
cd ottimizo && mvn compile
git add ottimizo/src/main/java/com/ottimizo/plans/ShoppingListSubstitution.java ottimizo/src/main/java/com/ottimizo/plans/ShoppingListSubstitutionRepository.java ottimizo/src/main/java/com/ottimizo/plans/ShoppingSuggestionRequest.java ottimizo/src/main/java/com/ottimizo/plans/ShoppingSuggestionRequestRepository.java
git commit -m "feat(ottimizo): entidades de substituicao/pedido de sugestao da lista de compras"
```

---

### Task 3 — `ShoppingListItem.sourceIngredientId` + ajuste de `ShoppingListService`

**Files:**
- Modify: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingListItem.java`
- Modify: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingListService.java`
- Modify: `ottimizo/src/test/java/com/ottimizo/plans/ShoppingListServiceTest.java`

> **Nota de âmbito desta sessão:** estes ficheiros não têm restrição de edição documentada para esta tarefa, mas não foram tocados durante o planeamento — descreve-se aqui a mudança exacta para quem implementar.

- [ ] **Step 1: Campo novo em `ShoppingListItem`**

```java
@Column(name = "source_ingredient_id")
private Long sourceIngredientId;
```

Preenchido no construtor (`origin == PLANO ? ingredientId : null`) e nunca alterado depois — getter simples `sourceIngredientId()`.

- [ ] **Step 2: `ShoppingListService.keyOf` passa a usar `sourceIngredientId`**

```java
private String keyOf(ShoppingListItem item) {
    Long stableId = item.sourceIngredientId() != null ? item.sourceIngredientId() : item.ingredientId();
    return stableId + "|" + (item.unit() == null ? "" : item.unit());
}
```

- [ ] **Step 3: `rebuildForPlan` aplica a substituição activa antes de gravar**

Depois de calcular `aggregates` (chave = `ingredientId original + unit`), antes do loop que cria/actualiza `ShoppingListItem`:

```java
Map<Long, Long> substitutionsByOriginalId = substitutions.findByShoppingListId(list.id()).stream()
    .collect(Collectors.toMap(ShoppingListSubstitution::originalIngredientId, ShoppingListSubstitution::substituteIngredientId));
```

Para cada `Aggregate`, se `substitutionsByOriginalId` contiver `agg.ingredient().id()`, procurar o `Ingredient` substituto (`ingredients.findById(...)`, tem de estar `active`); se existir e continuar da mesma família de unidade canónica do original, construir o item com os dados do **substituto** (nome/categoria/preço) mas manter `sourceIngredientId = agg.ingredient().id()` (o original) e a quantidade/unidade calculadas a partir da receita real. Se o substituto deixou de ser válido (inactivo, mudou de unidade), ignorar a substituição silenciosamente e cair no comportamento actual (mesmo espírito de fallback silencioso já usado no resto da classe).

- [ ] **Step 4: `applySubstitution`/`removeSubstitution`** — dois métodos novos em `ShoppingListService` (chamados pelo controller):

```java
@Transactional
public ShoppingListItemResponse applySubstitution(Long itemId, Long substituteIngredientId, CurrentUser actor);

@Transactional
public ShoppingListItemResponse removeSubstitution(Long itemId, CurrentUser actor);
```

`applySubstitution`: carrega o item por `id` + ownership (mesmo padrão de `setChecked`), rejeita itens `MANUAL` (`LSA001_VALIDATION` — não faz sentido substituir um item de texto livre sem ingrediente por trás), carrega o `Ingredient` substituto (`LSA005_NOT_FOUND` se não existir/inactivo), valida mesma família de unidade canónica do item actual (`LSA001_VALIDATION` senão), grava/actualiza a linha em `shopping_list_substitutions` com `originalIngredientId = item.sourceIngredientId()`, e aplica o resultado ao item imediatamente (para a resposta reflectir a troca sem esperar por um novo `GET`). `removeSubstitution`: apaga a linha de `shopping_list_substitutions`; não precisa de reverter campos à mão — o próximo `rebuildForPlan` (que corre em todo `GET`) já volta a mostrar o ingrediente original, porque a substituição deixou de existir.

- [ ] **Step 5: Testes novos em `ShoppingListServiceTest`**

- `rebuildForPlan_comSubstituicaoActiva_mostraOSubstitutoEPreservaChecked` — aplica uma substituição, marca `checked=true`, chama `rebuildForPlan` de novo, confirma que o item continua a mostrar o substituto E continua `checked`.
- `rebuildForPlan_substitutoFicaInactivo_revertaParaOriginal` — substituto marcado `active=false` entre duas chamadas, confirma fallback silencioso.
- `applySubstitution_itemManual_lancaValidacao`.
- `applySubstitution_unidadeIncompativel_lancaValidacao`.

- [ ] **Step 6: Correr os testes e commit**

```bash
cd ottimizo && mvn test -Dtest=ShoppingListServiceTest
git add ottimizo/src/main/java/com/ottimizo/plans/ShoppingListItem.java ottimizo/src/main/java/com/ottimizo/plans/ShoppingListService.java ottimizo/src/test/java/com/ottimizo/plans/ShoppingListServiceTest.java
git commit -m "feat(ottimizo): substituicao de ingrediente sobrevive a regeneracao da lista de compras"
```

---

### Task 4 — `ErrorCode` novo (limite diário)

**Files:** `ottimizo/src/main/java/com/ottimizo/common/error/ErrorCode.java`

- [ ] **Step 1: Confirmar o próximo número livre em `ErrorCode.java` no momento da implementação**

No momento desta análise a sequência vai até `LSA031`; há trabalho concorrente activo noutra frente (checker de segurança de saúde/alergia em `AiMealPlanService`) que pode já ter reservado `LSA032`+ entretanto — **não assumir `LSA032` sem reler o ficheiro real antes de editar**.

- [ ] **Step 2: Adicionar**

```java
LSA0XX_SHOPPING_SUGGESTIONS_LIMIT(HttpStatus.TOO_MANY_REQUESTS, "Limite diario de sugestoes de poupanca atingido."),
```

(`LSA0XX` é placeholder deliberado — substituir pelo número real confirmado no Step 1.)

- [ ] **Step 3: Commit**

```bash
git add ottimizo/src/main/java/com/ottimizo/common/error/ErrorCode.java
git commit -m "feat(ottimizo): codigo de erro para limite diario de sugestoes da lista de compras"
```

---

### Task 5 — `PromptKey` + `AiPromptService` (novo valor)

**Files:**
- Modify: `ottimizo/src/main/java/com/ottimizo/plans/PromptKey.java`
- Modify: `ottimizo/src/main/java/com/ottimizo/plans/AiPromptService.java`

- [ ] **Step 1: Acrescentar o valor ao enum**

```java
public enum PromptKey {
    WEEKLY_POOL_SYSTEM,
    ADHOC_SYSTEM,
    MEAL_COMPOSITION_RULES,
    SHOPPING_SUBSTITUTION_SYSTEM;
    ...
}
```

- [ ] **Step 2: `AiPromptService.siblingContext` — novo `case` (switch exaustivo, não compila sem isto)**

```java
case SHOPPING_SUBSTITUTION_SYSTEM -> "";
```

(sem prompts irmãos — não interpola nenhum outro `PromptKey`).

- [ ] **Step 3: `AiPromptService.validateFormat` — novo `case`**

```java
case SHOPPING_SUBSTITUTION_SYSTEM -> List.of("s");
```

e no `switch` de teste de formatação:

```java
case SHOPPING_SUBSTITUTION_SYSTEM -> content.formatted("linhas de exemplo");
```

- [ ] **Step 4: Compilar, correr testes existentes de `AiPromptServiceTest` (se existir) e commit**

```bash
cd ottimizo && mvn test -Dtest=AiPromptServiceTest
git add ottimizo/src/main/java/com/ottimizo/plans/PromptKey.java ottimizo/src/main/java/com/ottimizo/plans/AiPromptService.java
git commit -m "feat(ottimizo): novo PromptKey SHOPPING_SUBSTITUTION_SYSTEM"
```

---

### Task 6 — `ShoppingSuggestionService` (núcleo da funcionalidade)

**Files:**
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingSuggestionService.java`
- Create: `ottimizo/src/main/java/com/ottimizo/plans/ShoppingSubstitutionSuggestionResponse.java`
- Create: `ottimizo/src/test/java/com/ottimizo/plans/ShoppingSuggestionServiceTest.java`

**Interfaces:**
- Produces: `List<ShoppingSubstitutionSuggestionResponse> suggest(CurrentUser actor)`

- [ ] **Step 1: JSON Schema (Structured Outputs, `strict: true`)**

```java
private static final String SHOPPING_SUBSTITUTION_JSON_SCHEMA = """
    {
      "type": "object",
      "properties": {
        "suggestions": {
          "type": "array",
          "items": {
            "type": "object",
            "properties": {
              "originalIngredientId": {"type": "integer"},
              "suggestedIngredientId": {"type": "integer"},
              "reason": {"type": "string"}
            },
            "required": ["originalIngredientId", "suggestedIngredientId", "reason"],
            "additionalProperties": false
          }
        }
      },
      "required": ["suggestions"],
      "additionalProperties": false
    }
    """;
```

- [ ] **Step 2: `ShoppingSubstitutionSuggestionResponse` (DTO)**

```java
public record ShoppingSubstitutionSuggestionResponse(
    Long itemId,
    Long originalIngredientId,
    String originalIngredientName,
    Long suggestedIngredientId,
    String suggestedIngredientName,
    String unit,
    BigDecimal estimatedSavingsMt,
    String reason
) {
}
```

- [ ] **Step 3: Esqueleto do serviço**

```java
@Service
public class ShoppingSuggestionService {

    private static final Logger log = LoggerFactory.getLogger(ShoppingSuggestionService.class);
    private static final int MAX_ATTEMPTS = 2;
    private static final int MAX_ITEMS_CONSIDERED = 8;

    private final ShoppingListRepository shoppingLists;
    private final ShoppingListItemRepository shoppingListItems;
    private final ShoppingSuggestionRequestRepository suggestionRequests;
    private final IngredientRepository ingredients;
    private final ClientProfileRepository clientProfiles;
    private final AuditService audit;
    private final AiPromptService aiPromptService;
    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;

    @Value("${ottimizo.ai.shopping-suggestions-daily-limit:5}")
    private int dailyLimit = 5;

    public ShoppingSuggestionService(
        ShoppingListRepository shoppingLists,
        ShoppingListItemRepository shoppingListItems,
        ShoppingSuggestionRequestRepository suggestionRequests,
        IngredientRepository ingredients,
        ClientProfileRepository clientProfiles,
        AuditService audit,
        AiPromptService aiPromptService,
        ChatClient.Builder chatClientBuilder,
        ObjectMapper objectMapper
    ) {
        // ... atribuicao directa, chatClient = chatClientBuilder.build() (mesmo padrao das outras classes)
    }
}
```

Sem `self`/`@Async` (ver decisão na tabela acima) — todo o serviço é síncrono e `@Transactional` directamente nos métodos públicos.

- [ ] **Step 4: `suggest(CurrentUser actor)` — guardas antes de chamar IA**

```java
@Transactional
public List<ShoppingSubstitutionSuggestionResponse> suggest(CurrentUser actor) {
    enforceDailyLimit(actor.id());

    ClientProfile profile = clientProfiles.findByUserId(actor.id()).orElse(null);
    if (profile == null || profile.budgetBand() == null || profile.budgetBand() == BudgetBand.CONFORTAVEL) {
        return List.of();
    }

    ShoppingList list = shoppingLists.findByUserIdAndMealPlan_Status(actor.id(), MealPlanStatus.ACTIVE) // ou equivalente já usado por ShoppingListService
        .orElse(null);
    if (list == null) {
        return List.of();
    }

    List<ShoppingListItem> candidates = shoppingListItems.findByShoppingList_IdAndOriginAndEstimatedCostMtIsNotNullOrderByEstimatedCostMtDesc(
        list.id(), ShoppingListItemOrigin.PLANO
    ).stream().limit(MAX_ITEMS_CONSIDERED).toList();
    if (candidates.isEmpty()) {
        return List.of();
    }

    Map<String, List<Ingredient>> candidatesByCategory = buildSafeCandidatePool(candidates, profile);
    if (candidatesByCategory.isEmpty()) {
        return List.of();
    }

    return requestSuggestionsFromAi(candidates, candidatesByCategory);
}
```

(Nome exacto do método de repositório a confirmar/ajustar contra `ShoppingListRepository` real — o objectivo é "lista activa do utilizador", já resolvido de forma equivalente em `ShoppingListService.getForActivePlan`.)

- [ ] **Step 5: `enforceDailyLimit` — mesmo padrão de `AdHocRecipeService.createRequest`**

```java
private void enforceDailyLimit(Long userId) {
    OffsetDateTime startOfToday = LocalDate.now().atStartOfDay().atOffset(ZoneOffset.UTC);
    long requestedToday = suggestionRequests.countByUserIdAndCreatedAtGreaterThanEqual(userId, startOfToday);
    if (requestedToday >= dailyLimit) {
        throw new ServiceException(ErrorCode.LSA0XX_SHOPPING_SUGGESTIONS_LIMIT);
    }
    suggestionRequests.save(new ShoppingSuggestionRequest(userId));
}
```

- [ ] **Step 6: `buildSafeCandidatePool` — reaplica o filtro duro de `RecipeCatalogService` ao nível do ingrediente**

```java
private Map<String, List<Ingredient>> buildSafeCandidatePool(List<ShoppingListItem> candidates, ClientProfile profile) {
    boolean requiresGlutenFree = profile.healthConditions().contains(HealthCondition.DOENCA_CELIACA.name());
    Set<String> exclusionTerms = exclusionTerms(profile); // mesma normalizacao (trim + toLowerCase) que RecipeCatalogService.exclusionTerms

    Set<String> categories = candidates.stream().map(ShoppingListItem::category).collect(Collectors.toSet());
    Map<String, List<Ingredient>> byCategory = new LinkedHashMap<>();
    for (String category : categories) {
        List<Ingredient> pool = ingredients.findByActiveTrueAndCategory(category).stream()
            .filter(ingredient -> !requiresGlutenFree || !ingredient.containsGluten())
            .filter(ingredient -> !exclusionTerms.contains(ingredient.name().trim().toLowerCase(Locale.ROOT)))
            .filter(ingredient -> ingredient.referencePriceMt() != null)
            .toList();
        if (!pool.isEmpty()) {
            byCategory.put(category, pool);
        }
    }
    return byCategory;
}
```

Requer um método novo em `IngredientRepository`: `List<Ingredient> findByActiveTrueAndCategory(String category)`.

- [ ] **Step 7: `requestSuggestionsFromAi` — mesmo esqueleto de tentativas de `AdHocRecipeService.chooseRecipe`**

```java
private List<ShoppingSubstitutionSuggestionResponse> requestSuggestionsFromAi(
    List<ShoppingListItem> candidates, Map<String, List<Ingredient>> candidatesByCategory
) {
    Map<Long, ShoppingListItem> itemsByOriginalIngredientId = candidates.stream()
        .collect(Collectors.toMap(ShoppingListItem::sourceIngredientId, i -> i, (a, b) -> a));
    Set<Long> validSuggestedIds = candidatesByCategory.values().stream()
        .flatMap(List::stream).map(Ingredient::id).collect(Collectors.toSet());
    Map<Long, Ingredient> ingredientById = candidatesByCategory.values().stream()
        .flatMap(List::stream).collect(Collectors.toMap(Ingredient::id, i -> i, (a, b) -> a));

    for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
        try {
            String answer = chatClient.prompt()
                .system(systemPrompt())
                .user(userPrompt(candidates, candidatesByCategory))
                .options(shoppingSuggestionResponseOptions())
                .call()
                .content();
            JsonNode parsed = objectMapper.readTree(answer);
            List<ShoppingSubstitutionSuggestionResponse> result = parseSuggestions(
                parsed, itemsByOriginalIngredientId, validSuggestedIds, ingredientById
            );
            if (!result.isEmpty()) {
                return result;
            }
            log.info("Sugestoes de lista de compras: tentativa {}/{} nao devolveu nenhuma sugestao valida", attempt, MAX_ATTEMPTS);
        } catch (Exception ex) {
            log.warn("Sugestoes de lista de compras: tentativa {}/{} falhou: {}", attempt, MAX_ATTEMPTS, ex.toString(), ex);
        }
    }
    return List.of();
}
```

`parseSuggestions` valida, por sugestão (nunca falha o lote inteiro por uma entrada má — mesmo princípio de `parseGeneratedPoolItem`):
- `originalIngredientId` tem de estar em `itemsByOriginalIngredientId` (é uma das linhas realmente pedidas);
- `suggestedIngredientId` tem de estar em `validSuggestedIds` (paleta grounded, já filtrada por segurança/preço);
- `reason` não pode ser vazio (`isBlank`), corta a 140 caracteres por segurança de UI;
- calcula `estimatedSavingsMt` a partir de `item.estimatedCostMt()` vs. preço do substituto pró-rateado pela mesma quantidade (mesma fórmula de `estimateCost` em `ShoppingListService`, duplicada aqui — ver decisão de duplicação acima).

- [ ] **Step 8: `systemPrompt`/`userPrompt`/`shoppingSuggestionResponseOptions`** — seguir exactamente o padrão de `AdHocRecipeService.systemPrompt`/`userPrompt`/`adHocResponseOptions` (mesma forma de `OpenAiChatOptions.builder().responseFormat(...)`, mesmo `aiPromptService.getContent(PromptKey.SHOPPING_SUBSTITUTION_SYSTEM).formatted(linhasDoPrompt)`).

- [ ] **Step 9: Compilar**

```bash
cd ottimizo && mvn compile
```

- [ ] **Step 10: Commit**

```bash
git add ottimizo/src/main/java/com/ottimizo/plans/ShoppingSuggestionService.java ottimizo/src/main/java/com/ottimizo/plans/ShoppingSubstitutionSuggestionResponse.java
git commit -m "feat(ottimizo): ShoppingSuggestionService - sugestoes de substituicao sensiveis a orcamento"
```

---

### Task 7 — Testes de `ShoppingSuggestionServiceTest`

**Files:** `ottimizo/src/test/java/com/ottimizo/plans/ShoppingSuggestionServiceTest.java`

Seguir a convenção Mockito já usada em `AiMealPlanServiceTest`/`AdHocRecipeServiceTest`: `@ExtendWith(MockitoExtension.class)`, cadeia de 4 mocks (`ChatClient.Builder`, `ChatClient`, `ChatClient.ChatClientRequestSpec`, `ChatClient.CallResponseSpec`), `when(chatClientBuilder.build()).thenReturn(chatClient)` no `setUp()`. **Sem `ReflectionTestUtils.setField(service, "self", service)`** — este serviço não tem `self` (ver decisão acima), o que simplifica o `setUp()` face aos serviços existentes.

- [ ] **Step 1: `suggest_budgetBandConfortavel_naoChamaIA`** — perfil com `CONFORTAVEL`; `verify(chatClientBuilder, never()).build()` ou equivalente — confirmar que nenhuma chamada de IA acontece, resultado vazio.
- [ ] **Step 2: `suggest_semItensComCusto_devolveVazio`** — todos os itens `PLANO` com `estimatedCostMt == null`.
- [ ] **Step 3: `suggest_respostaValidaIA_devolveSugestaoComPoupancaCalculada`** — caminho feliz: um item caro (ex. bife), um candidato mais barato válido (ex. frango) na mesma categoria, IA devolve a sugestão, confirmar `estimatedSavingsMt` calculado correctamente.
- [ ] **Step 4: `suggest_iaSugereIngredienteForaDaPaleta_descartaSoEssaSugestao`** — IA devolve um `suggestedIngredientId` que não está na paleta filtrada (alucinação) — confirmar que essa sugestão é descartada sem lançar excepção.
- [ ] **Step 5: `suggest_candidatoComGluten_naoEntraNaPaleta`** — perfil com `DOENCA_CELIACA`, candidato com `containsGluten=true` no catálogo — confirmar que nunca chega a ser oferecido à IA (a paleta filtrada já o exclui antes da chamada).
- [ ] **Step 6: `suggest_iaEsgotaTentativas_devolveVazioSemLancar`** — `chatClient` lança excepção nas duas tentativas — resultado vazio, sem propagar.
- [ ] **Step 7: `suggest_limiteDiarioAtingido_lancaErro`** — `suggestionRequests.countByUserIdAndCreatedAtGreaterThanEqual` já no limite — `assertThatThrownBy(...).extracting("code").isEqualTo(ErrorCode.LSA0XX_SHOPPING_SUGGESTIONS_LIMIT)`.

- [ ] **Step 8: Correr os testes**

```bash
cd ottimizo && mvn test -Dtest=ShoppingSuggestionServiceTest
```

- [ ] **Step 9: Commit**

```bash
git add ottimizo/src/test/java/com/ottimizo/plans/ShoppingSuggestionServiceTest.java
git commit -m "test(ottimizo): cobertura de ShoppingSuggestionService"
```

---

### Task 8 — Endpoints (`ShoppingListController`)

**Files:** `ottimizo/src/main/java/com/ottimizo/plans/ShoppingListController.java`, `ApplySubstitutionRequest.java`

- [ ] **Step 1: `ApplySubstitutionRequest` (DTO)**

```java
public record ApplySubstitutionRequest(@NotNull Long ingredientId) {
}
```

- [ ] **Step 2: Três endpoints novos no controller**

```java
@PostMapping("/suggestions")
public ApiResponse<List<ShoppingSubstitutionSuggestionResponse>> suggestions(@AuthenticationPrincipal Jwt jwt) {
    CurrentUser actor = userContext.currentUser(jwt);
    return ApiResponse.success(shoppingSuggestionService.suggest(actor));
}

@PostMapping("/items/{id}/substitute")
public ApiResponse<ShoppingListItemResponse> substitute(
    @PathVariable Long id, @Valid @RequestBody ApplySubstitutionRequest request, @AuthenticationPrincipal Jwt jwt
) {
    CurrentUser actor = userContext.currentUser(jwt);
    return ApiResponse.success(shoppingListService.applySubstitution(id, request.ingredientId(), actor));
}

@DeleteMapping("/items/{id}/substitute")
public ApiResponse<ShoppingListItemResponse> removeSubstitute(@PathVariable Long id, @AuthenticationPrincipal Jwt jwt) {
    CurrentUser actor = userContext.currentUser(jwt);
    return ApiResponse.success(shoppingListService.removeSubstitution(id, actor));
}
```

Injectar `ShoppingSuggestionService` no construtor do controller.

- [ ] **Step 3: Compilar, correr a suite completa de `plans`**

```bash
cd ottimizo && mvn test -Dtest="com.ottimizo.plans.*"
```

- [ ] **Step 4: Commit**

```bash
git add ottimizo/src/main/java/com/ottimizo/plans/ShoppingListController.java ottimizo/src/main/java/com/ottimizo/plans/ApplySubstitutionRequest.java
git commit -m "feat(ottimizo): endpoints de sugestao/substituicao na lista de compras"
```

---

### Task 9 — Teste manual contra o backend real

**Files:** nenhum (validação)

- [ ] **Step 1: Perfil de teste com `budgetBand = BAIXO`**, plano activo com pelo menos um item caro com `estimatedCostMt` definido.
- [ ] **Step 2:**

```bash
curl -s -i -X POST http://localhost:8080/api/v1/me/shopping-list/suggestions -H "Authorization: Bearer $TOKEN"
```

Confirmar pelo menos uma sugestão plausível (mesma categoria, preço menor).

- [ ] **Step 3: Aplicar a substituição**

```bash
curl -s -i -X POST http://localhost:8080/api/v1/me/shopping-list/items/{id}/substitute \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"ingredientId": <suggestedIngredientId>}'
```

- [ ] **Step 4: Recarregar `GET /me/shopping-list`** e confirmar que o item continua a mostrar o substituto (prova de que `rebuildForPlan` preserva a troca).
- [ ] **Step 5: Remover a substituição e confirmar que volta ao ingrediente original no `GET` seguinte.**
- [ ] **Step 6: Repetir o pedido de sugestões 5 vezes seguidas (ou o valor de `dailyLimit`) e confirmar `429`/`LSA0XX_SHOPPING_SUGGESTIONS_LIMIT` na seguinte.**

---

### Task 10 — Frontend (Fase 2, só depois do backend validado)

**Files:**
- Modify: `levesabor-web/src/hooks/useShoppingList.ts`
- Modify: `levesabor-web/src/components/plan/ShoppingItemRow.tsx`
- Modify: `levesabor-web/src/types/api.d.ts` (via `npm run gen:types` + reconciliação manual)

- [ ] **Step 1: Regenerar tipos** a partir do OpenAPI actualizado com os três endpoints novos.
- [ ] **Step 2: `useShoppingSuggestions()`** — `useMutation` que chama `POST /me/shopping-list/suggestions` (accionado por um botão, não automático — mesmo motivo do backend não chamar isto em todo `GET`).
- [ ] **Step 3: `useApplySubstitution()`/`useRemoveSubstitution()`** — invalidam `shoppingListQueryKey` em sucesso (mesmo padrão de `useAddShoppingItem`).
- [ ] **Step 4: UI em `ShoppingItemRow`** — quando existir uma sugestão para esse item, mostrar um badge discreto ("💡 Poupa ~120 MT trocando por Peito de frango") com CTA "Trocar"/"Ignorar" — seguir `docs/plano/06-guia-de-copy-e-marca.md`: nunca soar a perda ("Ignorar" em vez de "Recusar"/"Descartar"), e o valor da poupança em destaque visual sobre o rótulo (mesmo princípio já aplicado em `ShoppingSummary`).
- [ ] **Step 5: Teste manual visual + Playwright (se existir spec equivalente em `e2e/`)**.
- [ ] **Step 6: Commit**

```bash
git add levesabor/levesabor-web/src/hooks/useShoppingList.ts levesabor/levesabor-web/src/components/plan/ShoppingItemRow.tsx levesabor/levesabor-web/src/types/api.d.ts
git commit -m "feat(levesabor-web): sugestoes de substituicao por orcamento na lista de compras"
```

---

## Self-Review

**Cobertura do pedido do utilizador:**
- "se a lista de compras fosse a IA a gerar, como seria essa lógica" → Parte 1 (estado actual, verificado no código) + Parte 2 (o que muda e o que não muda, com justificação explícita de cada exclusão).
- "tendo em conta o perfil de cada utilizador" → `budgetBand` como sinal central (hoje morto), `healthConditions`/`allergies`/`foodExclusions` reaplicados à substituição (nunca ignorados), `householdSize` já coberto pela agregação determinística existente (sem mudança necessária).
- "um plano de implementação" → Parte 3, 10 tasks com ficheiros, assinaturas, schema JSON, migração, plano de teste.

**Genuinamente novo vs. convenção reutilizada:**
- Novo: a tabela `shopping_list_substitutions` + `sourceIngredientId` como chave estável de correspondência — não há precedente disto no código actual (o mais próximo, `checked`/`haveQuantity`, sobrevive por já usar `ingredientId` como parte da chave, que nunca mudava até agora).
- Reutilizado sem alteração: Structured Outputs + `strict:true`, validação individual de cada sugestão contra catálogo real (nunca todo-ou-nada), `PromptKey`/`ai_prompts` editável pelo admin, `MAX_ATTEMPTS=2`, limite diário por `CurrentUser`, convenção de teste Mockito de 4 mocks.
- Deliberadamente descartado (com justificação): segundo passo "checker" de IA, IA a decidir quantidades/categoria/arredondamento, correcção da agregação "mês inteiro" (fica registada como achado para um cartão à parte, fora deste âmbito).

**Placeholders:** o número exacto de `ErrorCode` (`LSA0XX`) fica deliberadamente por confirmar — depende do estado real de `ErrorCode.java` no momento da implementação, que tem trabalho concorrente activo; resolver por leitura do ficheiro, não por suposição (mesmo espírito do único "placeholder" aceite no plano de referência de 2026-08-25).

// FE-D06 · T-18 Formulário de receita — partilhado entre nova/page.tsx e [id]/page.tsx.
// Ingredientes dinâmicos + passos ordenáveis + tags (vocabulário fechado) + macros calculadas
// pelo mock a partir dos ingredientes (com override manual opcional). Validação manual
// (useState + mapa de erros), mesmo padrão de src/app/admin/ingredientes/IngredientSheet.tsx.
"use client";

import { useEffect, useId, useState, type FormEvent } from "react";
import { Plus, Trash2, ArrowUp, ArrowDown } from "lucide-react";
import { ApiError } from "@/lib/api";
import { applySimpleFieldErrors, groupArrayFieldErrors, resolveApiFieldErrors } from "@/lib/formErrors";
import { useAdminIngredients } from "@/hooks/useAdminIngredients";
import {
  useCreateRecipe,
  useEstimateRecipeMacros,
  useUpdateRecipe,
  type Recipe,
  type RecipeMacroEstimate,
  type RecipeMacroEstimateOrigin,
  type RecipeRequest,
} from "@/hooks/useAdminRecipes";
import { HEALTH_TAGS_VOCAB } from "@/data/health-tags";
import { FormField, formFieldErrorId } from "@/components/ui/FormField";
import { Input } from "@/components/ui/Input";
import { Checkbox } from "@/components/ui/Checkbox";
import { Chip } from "@/components/ui/Chip";
import { Button } from "@/components/ui/Button";
import { Card } from "@/components/ui/Card";
import { MacroRing } from "@/components/macro-ring/MacroRing";
import { useToast } from "@/components/ui/Toast";
import styles from "./RecipeForm.module.css";

type IngredientRow = { key: string; ingredientId: string; name: string; quantity: string; unit: string };
type StepRow = { key: string; text: string };

export type RecipeFormProps = {
  mode: "create" | "edit";
  recipe?: Recipe;
  onSaved: (recipe: Recipe) => void;
};

type FormErrors = Partial<
  Record<"name" | "prepMinutes" | "servings" | "estimatedCostMt" | "ingredients" | "steps" | "overrideKcal", string>
>;

const ORIGIN_LABELS: Record<RecipeMacroEstimateOrigin, string> = {
  DIRECT: "Directo",
  TABLE: "Tabela",
  AI: "Estimado pela IA",
  MISSING: "Sem peso conhecido",
};

function pctToString(flat?: number | null, legacy?: number): string {
  const value = flat ?? legacy;
  return value != null ? String(value) : "";
}

function newKey(): string {
  return Math.random().toString(36).slice(2);
}

function toIngredientRows(recipe?: Recipe): IngredientRow[] {
  const lines = recipe?.ingredients ?? [];
  if (lines.length === 0) return [{ key: newKey(), ingredientId: "", name: "", quantity: "", unit: "" }];
  return lines.map((line) => ({
    key: newKey(),
    ingredientId: line.ingredientId != null ? String(line.ingredientId) : "",
    name: line.name ?? "",
    quantity: line.quantity != null ? String(line.quantity) : "",
    unit: line.unit ?? "",
  }));
}

function toStepRows(recipe?: Recipe): StepRow[] {
  const steps = recipe?.steps ?? [];
  if (steps.length === 0) return [{ key: newKey(), text: "" }, { key: newKey(), text: "" }];
  return [...steps]
    .sort((a, b) => (a.order ?? 0) - (b.order ?? 0))
    .map((step) => ({ key: newKey(), text: step.text ?? "" }));
}

const INGREDIENT_SEARCH_DEBOUNCE_MS = 300;

type IngredientPick = { id: number; name: string; baseUnit: string };

/**
 * Combo de pesquisa por nome (em vez de um <select> com os primeiros 100
 * ingredientes) — garante que qualquer ingrediente do catálogo, incluindo os
 * criados recentemente, é sempre alcançável, independentemente de quantos
 * existam. Um componente próprio por linha (em vez de um único fetch
 * partilhado) para poder chamar useAdminIngredients com a pesquisa da sua
 * própria linha sem violar as regras dos hooks dentro do .map().
 */
function IngredientCombobox({
  displayName,
  onSelect,
  error,
}: {
  displayName: string;
  onSelect: (ingredient: IngredientPick) => void;
  error?: boolean;
}) {
  const [query, setQuery] = useState(displayName);
  const [debouncedQuery, setDebouncedQuery] = useState(displayName);
  const [open, setOpen] = useState(false);

  useEffect(() => {
    setQuery(displayName);
  }, [displayName]);

  useEffect(() => {
    const timeout = setTimeout(() => setDebouncedQuery(query), INGREDIENT_SEARCH_DEBOUNCE_MS);
    return () => clearTimeout(timeout);
  }, [query]);

  const { data } = useAdminIngredients({ page: 0, size: 20, q: debouncedQuery });
  const options: IngredientPick[] = (data?.items ?? []).flatMap((ing) =>
    ing.id != null ? [{ id: ing.id, name: ing.name ?? `#${ing.id}`, baseUnit: ing.baseUnit ?? "" }] : [],
  );

  return (
    <div className={styles.combobox}>
      <Input
        aria-label="Ingrediente"
        placeholder="Pesquisar ingrediente…"
        value={query}
        error={error}
        onChange={(event) => {
          setQuery(event.target.value);
          setOpen(true);
        }}
        onFocus={() => setOpen(true)}
        onBlur={() => setTimeout(() => setOpen(false), 150)}
      />
      {open && query.trim().length > 0 && options.length > 0 ? (
        <ul className={styles.comboboxResults}>
          {options.map((ing) => (
            <li key={ing.id}>
              <button
                type="button"
                className={styles.comboboxOption}
                onMouseDown={(event) => event.preventDefault()}
                onClick={() => {
                  onSelect(ing);
                  setQuery(ing.name);
                  setOpen(false);
                }}
              >
                {ing.name}
              </button>
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  );
}

export function RecipeForm({ mode, recipe, onSaved }: RecipeFormProps) {
  const idPrefix = useId();
  const { showToast } = useToast();
  const createRecipe = useCreateRecipe();
  const updateRecipe = useUpdateRecipe(recipe?.id ?? -1);
  const mutation = mode === "edit" ? updateRecipe : createRecipe;

  const [name, setName] = useState(recipe?.name ?? "");
  const [description, setDescription] = useState(recipe?.description ?? "");
  const [prepMinutes, setPrepMinutes] = useState(recipe?.prepMinutes != null ? String(recipe.prepMinutes) : "");
  const [servings, setServings] = useState(recipe?.servings != null ? String(recipe.servings) : "1");
  const [estimatedCostMt, setEstimatedCostMt] = useState(
    recipe?.estimatedCostMt != null ? String(recipe.estimatedCostMt) : "",
  );
  const [ingredients, setIngredients] = useState<IngredientRow[]>(() => toIngredientRows(recipe));
  const [steps, setSteps] = useState<StepRow[]>(() => toStepRows(recipe));
  const [healthTags, setHealthTags] = useState<string[]>(recipe?.healthTags ?? []);
  const [useOverride, setUseOverride] = useState(recipe?.macrosOverride ?? false);
  const [overrideKcal, setOverrideKcal] = useState(
    recipe?.macrosOverride && recipe.kcal != null ? String(recipe.kcal) : "",
  );
  const [overrideMacros, setOverrideMacros] = useState(() =>
    recipe?.macrosOverride
      ? {
          proteina: pctToString(recipe.proteinPct, recipe.macros?.proteina),
          carbs: pctToString(recipe.carbsPct, recipe.macros?.carbs),
          gordura: pctToString(recipe.fatPct, recipe.macros?.gordura),
          fibra: pctToString(recipe.fiberPct, recipe.macros?.fibra),
        }
      : { proteina: "", carbs: "", gordura: "", fibra: "" },
  );
  const estimateMacros = useEstimateRecipeMacros();
  const [estimate, setEstimate] = useState<RecipeMacroEstimate | null>(null);
  const [errors, setErrors] = useState<FormErrors>({});
  const [ingredientErrors, setIngredientErrors] = useState<Record<string, string>>({});
  const [stepErrors, setStepErrors] = useState<Record<string, string>>({});
  const [submitError, setSubmitError] = useState<string | null>(null);

  function updateIngredientRow(key: string, patch: Partial<IngredientRow>) {
    setIngredients((rows) => rows.map((row) => (row.key === key ? { ...row, ...patch } : row)));
  }

  function handleIngredientSelect(key: string, ingredient: IngredientPick) {
    updateIngredientRow(key, {
      ingredientId: String(ingredient.id),
      name: ingredient.name,
      unit: ingredient.baseUnit,
    });
  }

  function addIngredientRow() {
    setIngredients((rows) => [...rows, { key: newKey(), ingredientId: "", name: "", quantity: "", unit: "" }]);
  }

  function removeIngredientRow(key: string) {
    setIngredients((rows) => (rows.length <= 1 ? rows : rows.filter((row) => row.key !== key)));
  }

  function addStep() {
    setSteps((rows) => [...rows, { key: newKey(), text: "" }]);
  }

  function removeStep(key: string) {
    setSteps((rows) => (rows.length <= 1 ? rows : rows.filter((row) => row.key !== key)));
  }

  function moveStep(index: number, direction: -1 | 1) {
    setSteps((rows) => {
      const target = index + direction;
      if (target < 0 || target >= rows.length) return rows;
      const next = [...rows];
      [next[index], next[target]] = [next[target], next[index]];
      return next;
    });
  }

  function toggleTag(tag: string) {
    setHealthTags((tags) => (tags.includes(tag) ? tags.filter((t) => t !== tag) : [...tags, tag]));
  }

  function validate(): FormErrors {
    const nextErrors: FormErrors = {};
    if (name.trim().length < 2) nextErrors.name = "O nome deve ter pelo menos 2 caracteres.";
    if (!prepMinutes || Number(prepMinutes) < 0) nextErrors.prepMinutes = "Indica os minutos de preparação.";
    if (!servings || Number(servings) < 1) nextErrors.servings = "Indica o número de doses (mínimo 1).";
    const validIngredients = ingredients.filter((row) => row.ingredientId && row.quantity);
    if (validIngredients.length === 0) nextErrors.ingredients = "Adiciona pelo menos um ingrediente com quantidade.";
    const validSteps = steps.filter((row) => row.text.trim().length > 0);
    if (validSteps.length < 2) nextErrors.steps = "Adiciona pelo menos 2 passos.";
    if (useOverride && (overrideKcal.trim() === "" || Number(overrideKcal) < 0 || Number(overrideKcal) > 900)) {
      nextErrors.overrideKcal = "Indica as calorias da receita (entre 0 e 900).";
    }
    return nextErrors;
  }

  const estimableLines = ingredients
    .filter((row) => row.ingredientId && row.quantity && row.unit.trim())
    .map((row) => ({ ingredientId: Number(row.ingredientId), quantity: Number(row.quantity), unit: row.unit.trim() }));

  function handleEstimate() {
    setEstimate(null);
    estimateMacros.mutate(estimableLines, { onSuccess: setEstimate });
  }

  function applyEstimate() {
    if (!estimate) return;
    setUseOverride(true);
    setOverrideKcal(String(Math.round(estimate.kcal)));
    setOverrideMacros({
      proteina: String(estimate.proteinPct),
      carbs: String(estimate.carbsPct),
      gordura: String(estimate.fatPct),
      fibra: String(estimate.fiberPct),
    });
    showToast("Valores aplicados ao formulário. Revê-os e guarda a receita para os manter.");
  }

  const estimateError = estimateMacros.error
    ? estimateMacros.error instanceof ApiError
      ? estimateMacros.error.message
      : "Não foi possível estimar agora. Podes tentar outra vez ou preencher os valores à mão."
    : null;

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    const validationErrors = validate();
    setErrors(validationErrors);
    if (Object.keys(validationErrors).length > 0) return;

    const body: RecipeRequest = {
      name: name.trim(),
      description: description.trim() || null,
      prepMinutes: Number(prepMinutes),
      servings: Number(servings),
      estimatedCostMt: estimatedCostMt.trim() ? Number(estimatedCostMt) : null,
      healthTags,
      ingredients: ingredients
        .filter((row) => row.ingredientId && row.quantity)
        .map((row) => ({
          ingredientId: Number(row.ingredientId),
          name: row.name,
          quantity: Number(row.quantity),
          unit: row.unit,
        })),
      steps: steps
        .filter((row) => row.text.trim().length > 0)
        .map((row, index) => ({ order: index + 1, text: row.text.trim() })),
      macrosOverride: useOverride,
      ...(useOverride
        ? {
            kcal: Number(overrideKcal) || 0,
            proteinPct: Number(overrideMacros.proteina) || 0,
            carbsPct: Number(overrideMacros.carbs) || 0,
            fatPct: Number(overrideMacros.gordura) || 0,
            fiberPct: Number(overrideMacros.fibra) || 0,
          }
        : {}),
    };

    setSubmitError(null);
    setIngredientErrors({});
    setStepErrors({});
    mutation.mutate(body, {
      onSuccess: (saved) => {
        showToast(mode === "edit" ? "Receita atualizada." : "Receita criada.");
        onSaved(saved);
      },
      onError: (error) => {
        if (!(error instanceof ApiError)) {
          setSubmitError("Não foi possível guardar a receita.");
          return;
        }
        if (error.code === "LSA006_DUPLICATE" && !error.fieldErrors?.length) {
          setErrors((current) => ({ ...current, name: error.message }));
          return;
        }
        if (error.fieldErrors?.length) {
          const resolved = resolveApiFieldErrors(error.fieldErrors);
          setErrors((current) => applySimpleFieldErrors(resolved, current));

          const validIngredientRows = ingredients.filter((row) => row.ingredientId && row.quantity);
          const ingredientGrouped = groupArrayFieldErrors(resolved, "ingredients");
          const nextIngredientErrors: Record<string, string> = {};
          ingredientGrouped.forEach((messages, index) => {
            const row = validIngredientRows[index];
            if (row) nextIngredientErrors[row.key] = `${row.name || "Ingrediente"}: ${messages.join(" ")}`;
          });
          setIngredientErrors(nextIngredientErrors);

          const validStepRows = steps.filter((row) => row.text.trim().length > 0);
          const stepGrouped = groupArrayFieldErrors(resolved, "steps");
          const nextStepErrors: Record<string, string> = {};
          stepGrouped.forEach((messages, index) => {
            const row = validStepRows[index];
            if (row) nextStepErrors[row.key] = messages.join(" ");
          });
          setStepErrors(nextStepErrors);

          const fieldToId: Record<string, string> = {
            name: nameId,
            prepMinutes: prepId,
            servings: servingsId,
            estimatedCostMt: costId,
          };
          const firstSimple = resolved.find((item) => item.simpleField && fieldToId[item.simpleField]);
          if (firstSimple?.simpleField) {
            document.getElementById(fieldToId[firstSimple.simpleField])?.focus();
          } else {
            const firstRowKey = Object.keys(nextIngredientErrors)[0];
            if (firstRowKey) {
              document.getElementById(`ingredient-row-${firstRowKey}`)?.scrollIntoView({
                behavior: "smooth",
                block: "center",
              });
            }
          }
          return;
        }
        setSubmitError(error.message);
      },
    });
  }

  const nameId = `${idPrefix}-name`;
  const descriptionId = `${idPrefix}-description`;
  const prepId = `${idPrefix}-prep`;
  const servingsId = `${idPrefix}-servings`;
  const costId = `${idPrefix}-cost`;

  return (
    <form onSubmit={handleSubmit} noValidate className={styles.form}>
      <Card className={styles.section}>
        <FormField label="Nome" htmlFor={nameId} required error={errors.name}>
          <Input
            id={nameId}
            value={name}
            error={!!errors.name}
            aria-describedby={errors.name ? formFieldErrorId(nameId) : undefined}
            onChange={(event) => setName(event.target.value)}
          />
        </FormField>

        <FormField label="Descrição" htmlFor={descriptionId} hint="Opcional.">
          <textarea
            id={descriptionId}
            className={styles.textarea}
            value={description ?? ""}
            onChange={(event) => setDescription(event.target.value)}
          />
        </FormField>

        <div className={styles.row}>
          <FormField label="Preparação (min)" htmlFor={prepId} required error={errors.prepMinutes}>
            <Input
              id={prepId}
              type="number"
              min={0}
              value={prepMinutes}
              error={!!errors.prepMinutes}
              onChange={(event) => setPrepMinutes(event.target.value)}
            />
          </FormField>
          <FormField label="Doses" htmlFor={servingsId} required error={errors.servings}>
            <Input
              id={servingsId}
              type="number"
              min={1}
              value={servings}
              error={!!errors.servings}
              onChange={(event) => setServings(event.target.value)}
            />
          </FormField>
          <FormField
            label="Custo estimado (MT)"
            htmlFor={costId}
            hint="Opcional. Se deixar em branco, é calculado a partir do custo dos ingredientes."
            error={errors.estimatedCostMt}
          >
            <Input
              id={costId}
              type="number"
              min={0}
              value={estimatedCostMt}
              error={!!errors.estimatedCostMt}
              onChange={(event) => setEstimatedCostMt(event.target.value)}
            />
          </FormField>
        </div>
      </Card>

      <Card className={styles.section}>
        <h2 className={styles.sectionTitle}>Ingredientes</h2>
        {errors.ingredients ? <p className={styles.fieldError}>{errors.ingredients}</p> : null}

        {ingredients.map((row) => (
          <div key={row.key} id={`ingredient-row-${row.key}`}>
            <div className={styles.ingredientRow}>
              <IngredientCombobox
                displayName={row.name}
                error={!!ingredientErrors[row.key]}
                onSelect={(ingredient) => handleIngredientSelect(row.key, ingredient)}
              />
              <Input
                aria-label="Quantidade"
                type="number"
                min={0}
                step="any"
                placeholder="Qtd."
                error={!!ingredientErrors[row.key]}
                value={row.quantity}
                onChange={(event) => updateIngredientRow(row.key, { quantity: event.target.value })}
              />
              <Input
                aria-label="Unidade"
                placeholder="Unidade"
                error={!!ingredientErrors[row.key]}
                value={row.unit}
                onChange={(event) => updateIngredientRow(row.key, { unit: event.target.value })}
              />
              <button
                type="button"
                className={styles.iconButton}
                aria-label="Remover ingrediente"
                onClick={() => removeIngredientRow(row.key)}
              >
                <Trash2 size={16} aria-hidden="true" />
              </button>
            </div>
            {ingredientErrors[row.key] ? <p className={styles.fieldError}>{ingredientErrors[row.key]}</p> : null}
          </div>
        ))}

        <Button type="button" variant="secondary" size="sm" onClick={addIngredientRow}>
          <Plus size={16} aria-hidden="true" /> Adicionar ingrediente
        </Button>
      </Card>

      <Card className={styles.section}>
        <h2 className={styles.sectionTitle}>Passos</h2>
        {errors.steps ? <p className={styles.fieldError}>{errors.steps}</p> : null}

        {steps.map((row, index) => (
          <div key={row.key} id={`step-row-${row.key}`}>
            <div className={styles.stepRow}>
              <span className={styles.stepNumber}>{index + 1}</span>
              <Input
                aria-label={`Passo ${index + 1}`}
                value={row.text}
                error={!!stepErrors[row.key]}
                onChange={(event) => setSteps((rows) => rows.map((r) => (r.key === row.key ? { ...r, text: event.target.value } : r)))}
              />
              <div className={styles.stepActions}>
                <button
                  type="button"
                  className={styles.iconButton}
                  aria-label={`Mover passo ${index + 1} para cima`}
                  disabled={index === 0}
                  onClick={() => moveStep(index, -1)}
                >
                  <ArrowUp size={16} aria-hidden="true" />
                </button>
                <button
                  type="button"
                  className={styles.iconButton}
                  aria-label={`Mover passo ${index + 1} para baixo`}
                  disabled={index === steps.length - 1}
                  onClick={() => moveStep(index, 1)}
                >
                  <ArrowDown size={16} aria-hidden="true" />
                </button>
                <button
                  type="button"
                  className={styles.iconButton}
                  aria-label={`Remover passo ${index + 1}`}
                  onClick={() => removeStep(row.key)}
                >
                  <Trash2 size={16} aria-hidden="true" />
                </button>
              </div>
            </div>
            {stepErrors[row.key] ? <p className={styles.fieldError}>{stepErrors[row.key]}</p> : null}
          </div>
        ))}

        <Button type="button" variant="secondary" size="sm" onClick={addStep}>
          <Plus size={16} aria-hidden="true" /> Adicionar passo
        </Button>
      </Card>

      <Card className={styles.section}>
        <h2 className={styles.sectionTitle}>Tags de saúde</h2>
        <div className={styles.tagRow}>
          {HEALTH_TAGS_VOCAB.map((tag) => (
            <button
              key={tag.value}
              type="button"
              onClick={() => toggleTag(tag.value)}
              className={styles.tagButton}
              aria-pressed={healthTags.includes(tag.value)}
            >
              <Chip variant={healthTags.includes(tag.value) ? "cream" : "tan"}>{tag.label}</Chip>
            </button>
          ))}
        </div>
      </Card>

      <Card className={styles.section}>
        <h2 className={styles.sectionTitle}>Macros</h2>
        {recipe?.kcal ? (
          <div className={styles.macroPanel}>
            <MacroRing
              size="md"
              kcal={recipe.kcal}
              macros={{
                proteina: recipe.macros?.proteina ?? 0,
                carbs: recipe.macros?.carbs ?? 0,
                gordura: recipe.macros?.gordura ?? 0,
                fibra: recipe.macros?.fibra ?? 0,
              }}
            />
            <p className={styles.macroHint}>
              {recipe.macrosOverride
                ? "Valores definidos à mão. Não mudam quando alteras os ingredientes."
                : "Calculadas automaticamente a partir dos ingredientes. Guarda a receita outra vez depois de alterar ingredientes para atualizar."}
            </p>
          </div>
        ) : (
          <p className={styles.macroHint}>As macros são calculadas automaticamente ao guardar a receita.</p>
        )}

        <div className={styles.estimateActions}>
          <Button
            type="button"
            variant="secondary"
            size="sm"
            loading={estimateMacros.isPending}
            disabled={estimableLines.length === 0 || estimateMacros.isPending}
            onClick={handleEstimate}
          >
            Estimar com IA
          </Button>
          <p className={styles.macroHint}>
            Calcula as calorias a partir dos ingredientes do catálogo. Tu revês o resultado antes de o aplicares, e
            nada é guardado até guardares a receita.
          </p>
        </div>
        {estimateError ? (
          <p role="alert" className={styles.submitError}>
            {estimateError}
          </p>
        ) : null}

        {estimate ? (
          <div className={styles.estimatePanel} aria-label="Detalhe da estimativa de calorias">
            <div className={styles.estimateTableWrap}>
              <table className={styles.estimateTable}>
                <thead>
                  <tr>
                    <th scope="col">Ingrediente</th>
                    <th scope="col">Quantidade</th>
                    <th scope="col" className={styles.estimateNumber}>Gramas usadas</th>
                    <th scope="col" className={styles.estimateNumber}>kcal / 100 g</th>
                    <th scope="col" className={styles.estimateNumber}>kcal</th>
                    <th scope="col">Origem</th>
                  </tr>
                </thead>
                <tbody>
                  {estimate.lines.map((line, index) => (
                    <tr key={`${line.ingredientId}-${index}`}>
                      <td>{line.ingredientName}</td>
                      <td>
                        {line.quantity} {line.unit}
                      </td>
                      <td className={styles.estimateNumber}>{line.gramsUsed ?? "—"}</td>
                      <td className={styles.estimateNumber}>{line.kcalPer100g}</td>
                      <td className={styles.estimateNumber}>{line.kcal}</td>
                      <td>{ORIGIN_LABELS[line.origin]}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <p className={styles.estimateTotal}>
              Total estimado: <strong>{estimate.kcal} kcal</strong> · proteína {estimate.proteinPct}% · hidratos{" "}
              {estimate.carbsPct}% · gordura {estimate.fatPct}% · fibra {estimate.fiberPct}%
            </p>
            {estimate.warnings.length > 0 ? (
              <div>
                <p className={styles.macroHint}>Para rever antes de aplicar:</p>
                <ul className={styles.estimateList}>
                  {estimate.warnings.map((warning) => (
                    <li key={warning}>{warning}</li>
                  ))}
                </ul>
              </div>
            ) : null}
            {estimate.kcalSuggestions.length > 0 ? (
              <div>
                <p className={styles.macroHint}>
                  Sugestões de calorias por 100 g para ingredientes sem valor registado. São só informativas e não
                  alteram o catálogo:
                </p>
                <ul className={styles.estimateList}>
                  {estimate.kcalSuggestions.map((suggestion) => (
                    <li key={suggestion.ingredientId}>
                      {suggestion.ingredientName}: cerca de {suggestion.kcalPer100g} kcal / 100 g
                    </li>
                  ))}
                </ul>
              </div>
            ) : null}
            <div>
              <Button type="button" variant="primary" size="sm" onClick={applyEstimate}>
                Aplicar estes valores
              </Button>
            </div>
          </div>
        ) : null}

        <Checkbox
          label="Usar valores de macros personalizados (em vez do cálculo automático)"
          checked={useOverride}
          onChange={(event) => setUseOverride(event.target.checked)}
        />

        {useOverride ? (
          <div className={styles.row}>
            <FormField label="Calorias (kcal)" htmlFor={`${idPrefix}-ov-k`} required error={errors.overrideKcal}>
              <Input
                id={`${idPrefix}-ov-k`}
                type="number"
                min={0}
                max={900}
                value={overrideKcal}
                error={!!errors.overrideKcal}
                onChange={(event) => setOverrideKcal(event.target.value)}
              />
            </FormField>
            <FormField label="Proteína %" htmlFor={`${idPrefix}-ov-p`}>
              <Input
                id={`${idPrefix}-ov-p`}
                type="number"
                min={0}
                max={100}
                value={overrideMacros.proteina}
                onChange={(event) => setOverrideMacros((v) => ({ ...v, proteina: event.target.value }))}
              />
            </FormField>
            <FormField label="Carbs %" htmlFor={`${idPrefix}-ov-c`}>
              <Input
                id={`${idPrefix}-ov-c`}
                type="number"
                min={0}
                max={100}
                value={overrideMacros.carbs}
                onChange={(event) => setOverrideMacros((v) => ({ ...v, carbs: event.target.value }))}
              />
            </FormField>
            <FormField label="Gordura %" htmlFor={`${idPrefix}-ov-g`}>
              <Input
                id={`${idPrefix}-ov-g`}
                type="number"
                min={0}
                max={100}
                value={overrideMacros.gordura}
                onChange={(event) => setOverrideMacros((v) => ({ ...v, gordura: event.target.value }))}
              />
            </FormField>
            <FormField label="Fibra %" htmlFor={`${idPrefix}-ov-f`}>
              <Input
                id={`${idPrefix}-ov-f`}
                type="number"
                min={0}
                max={100}
                value={overrideMacros.fibra}
                onChange={(event) => setOverrideMacros((v) => ({ ...v, fibra: event.target.value }))}
              />
            </FormField>
          </div>
        ) : null}
      </Card>

      {submitError ? (
        <p role="alert" className={styles.submitError}>
          {submitError}
        </p>
      ) : null}

      <div className={styles.actions}>
        <Button type="submit" variant="primary" loading={mutation.isPending} disabled={mutation.isPending}>
          {mode === "edit" ? "Guardar alterações" : "Criar receita"}
        </Button>
      </div>
    </form>
  );
}

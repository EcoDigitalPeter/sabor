"use client";

import { useEffect, useState } from "react";
import { Bot, Check, RotateCcw, X } from "lucide-react";
import { ApiError } from "@/lib/api";
import {
  useAdminPrompt,
  useAdminPrompts,
  useApprovePrompt,
  useDraftPrompt,
  type AiPromptDraftResponse,
  type PromptKey,
} from "@/hooks/useAdminPrompts";
import { BottomSheet } from "@/components/ui/BottomSheet";
import { Button } from "@/components/ui/Button";
import { useToast } from "@/components/ui/Toast";
import styles from "./page.module.css";

const PROMPT_LABELS: Record<PromptKey, string> = {
  WEEKLY_POOL_SYSTEM: "Selecção semanal de receitas",
  ADHOC_SYSTEM: "Receita imediata (pedir agora)",
  MEAL_COMPOSITION_RULES: "Regras de composição de refeições",
};

const PROMPT_ORDER: PromptKey[] = ["WEEKLY_POOL_SYSTEM", "ADHOC_SYSTEM", "MEAL_COMPOSITION_RULES"];

function formatDate(value?: string | null): string {
  if (!value) return "Ainda sem data de actualização";
  return new Intl.DateTimeFormat("pt-PT", { dateStyle: "medium", timeStyle: "short" }).format(new Date(value));
}

export default function AdminPromptsPage() {
  const [selectedKey, setSelectedKey] = useState<PromptKey | null>(null);
  const [instruction, setInstruction] = useState("");
  const [draft, setDraft] = useState<AiPromptDraftResponse | null>(null);
  const [error, setError] = useState<string | null>(null);
  const { showToast } = useToast();

  const prompts = useAdminPrompts();
  const selectedPrompt = useAdminPrompt(selectedKey);
  const draftPrompt = useDraftPrompt(selectedKey ?? "WEEKLY_POOL_SYSTEM");
  const approvePrompt = useApprovePrompt(selectedKey ?? "WEEKLY_POOL_SYSTEM");

  useEffect(() => {
    setInstruction("");
    setDraft(null);
    setError(null);
  }, [selectedKey]);

  const promptsByKey = new Map((prompts.data ?? []).map((prompt) => [prompt.promptKey, prompt]));

  function handleGenerateDraft() {
    if (!selectedKey || instruction.trim().length < 3) {
      setError("Escreve primeiro a alteração que queres testar.");
      return;
    }
    setError(null);
    draftPrompt.mutate(
      { instruction: instruction.trim() },
      {
        onSuccess: (response) => setDraft(response),
        onError: (err) =>
          setError(err instanceof ApiError ? err.message : "Não foi possível gerar a sugestão."),
      },
    );
  }

  function handleApprove() {
    if (!selectedKey || !draft?.draftContent) return;
    approvePrompt.mutate(
      { content: draft.draftContent, instruction: instruction.trim() },
      {
        onSuccess: () => {
          showToast("Prompt actualizado.");
          setDraft(null);
          setInstruction("");
        },
        onError: (err) =>
          setError(err instanceof ApiError ? err.message : "Não foi possível aplicar a sugestão."),
      },
    );
  }

  const currentContent =
    selectedPrompt.data?.content ?? (selectedKey ? promptsByKey.get(selectedKey)?.content : undefined) ?? "";

  return (
    <div className={styles.page}>
      <header className={styles.header}>
        <div>
          <h1 className={styles.title}>Prompts de IA</h1>
          <p className={styles.subtitle}>
            Descreve a alteração em linguagem natural, revê a sugestão da IA e aplica só quando estiver pronta.
          </p>
        </div>
      </header>

      <div className={styles.promptList}>
        {PROMPT_ORDER.map((key) => {
          const prompt = promptsByKey.get(key);
          return (
            <button key={key} type="button" className={styles.promptButton} onClick={() => setSelectedKey(key)}>
              <span className={styles.promptName}>{PROMPT_LABELS[key]}</span>
              <span className={styles.promptMeta}>{formatDate(prompt?.updatedAt)}</span>
            </button>
          );
        })}
      </div>

      {prompts.isError ? (
        <p role="alert" className={styles.error}>
          Não foi possível carregar os prompts.
        </p>
      ) : null}

      <BottomSheet open={selectedKey !== null} onClose={() => setSelectedKey(null)}>
        <div className={styles.sheet}>
          <h2 className={styles.sheetTitle}>{selectedKey ? PROMPT_LABELS[selectedKey] : "Prompt"}</h2>

          <section>
            <p className={styles.sectionLabel}>Actual</p>
            <pre className={styles.codeBlock}>{selectedPrompt.isLoading ? "A carregar..." : currentContent}</pre>
          </section>

          <section>
            <label className={styles.sectionLabel} htmlFor="prompt-instruction">
              O que queres alterar?
            </label>
            <textarea
              id="prompt-instruction"
              className={styles.textarea}
              value={instruction}
              placeholder="Ex.: tornar os passos mais específicos, com tempos aproximados e técnicas de preparação."
              onChange={(event) => setInstruction(event.target.value)}
            />
          </section>

          <div className={styles.actions}>
            <Button type="button" variant="primary" loading={draftPrompt.isPending} onClick={handleGenerateDraft}>
              <Bot size={16} aria-hidden="true" /> Gerar sugestão com IA
            </Button>
          </div>

          {draft ? (
            <>
              <div className={styles.comparison}>
                <section>
                  <p className={styles.sectionLabel}>Actual</p>
                  <pre className={styles.codeBlock}>{draft.currentContent}</pre>
                </section>
                <section>
                  <p className={styles.sectionLabel}>Sugestão da IA</p>
                  <pre className={styles.codeBlock}>{draft.draftContent}</pre>
                </section>
              </div>

              <div className={styles.actions}>
                <Button type="button" variant="primary" loading={approvePrompt.isPending} onClick={handleApprove}>
                  <Check size={16} aria-hidden="true" /> Aprovar e aplicar
                </Button>
                <Button type="button" variant="secondary" onClick={() => setDraft(null)}>
                  <RotateCcw size={16} aria-hidden="true" /> Descartar sugestão
                </Button>
              </div>
            </>
          ) : null}

          {error ? (
            <p role="alert" className={styles.error}>
              {error}
            </p>
          ) : null}

          <div className={styles.actions}>
            <Button type="button" variant="ghost" onClick={() => setSelectedKey(null)}>
              <X size={16} aria-hidden="true" /> Fechar
            </Button>
          </div>
        </div>
      </BottomSheet>
    </div>
  );
}

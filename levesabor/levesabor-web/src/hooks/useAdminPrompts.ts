// Admin prompts de IA -- lista, detalhe, rascunho por IA e aprovacao.
"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "@/lib/api";
import type { components } from "@/types/api";

export type AiPrompt = components["schemas"]["AiPrompt"];
export type AiPromptDraftRequest = components["schemas"]["AiPromptDraftRequest"];
export type AiPromptDraftResponse = components["schemas"]["AiPromptDraftResponse"];
export type AiPromptApproveRequest = components["schemas"]["AiPromptApproveRequest"];
export type PromptKey = "WEEKLY_POOL_SYSTEM" | "ADHOC_SYSTEM" | "MEAL_COMPOSITION_RULES";

export function adminPromptsQueryKey() {
  return ["admin-prompts"] as const;
}

export function adminPromptQueryKey(key: PromptKey | null) {
  return ["admin-prompt", key] as const;
}

export function useAdminPrompts() {
  return useQuery({
    queryKey: adminPromptsQueryKey(),
    queryFn: () => api<AiPrompt[]>("/admin/ai-prompts"),
  });
}

export function useAdminPrompt(key: PromptKey | null) {
  return useQuery({
    queryKey: adminPromptQueryKey(key),
    queryFn: () => api<AiPrompt>(`/admin/ai-prompts/${key}`),
    enabled: key !== null,
  });
}

export function useDraftPrompt(key: PromptKey) {
  return useMutation({
    mutationFn: (body: AiPromptDraftRequest) =>
      api<AiPromptDraftResponse>(`/admin/ai-prompts/${key}/draft`, {
        method: "POST",
        body: JSON.stringify(body),
      }),
  });
}

export function useApprovePrompt(key: PromptKey) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (body: AiPromptApproveRequest) =>
      api<AiPrompt>(`/admin/ai-prompts/${key}/approve`, {
        method: "POST",
        body: JSON.stringify(body),
      }),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: adminPromptsQueryKey() });
      queryClient.invalidateQueries({ queryKey: adminPromptQueryKey(key) });
    },
  });
}

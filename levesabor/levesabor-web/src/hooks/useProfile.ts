"use client";

import { useQuery } from "@tanstack/react-query";
import { api } from "@/lib/api";
import type { components } from "@/types/api";

export type Profile = components["schemas"]["Profile"];

export const profileQueryKey = ["profile"] as const;

// Perfil do cliente - GET /me/profile. Partilhado entre ecras que precisam de contexto do agregado familiar.
export function useProfile() {
  return useQuery({
    queryKey: profileQueryKey,
    queryFn: () => api<Profile>("/me/profile"),
    retry: false,
  });
}

// FE-C09 - useOrders - GET /stores + GET/POST /me/orders + PATCH /me/orders/{id}/cancel (F3-CLI-07)
// "Encomendar rancho" - pedir itens da lista de compras a uma loja parceira. Sem pagamento nem
// escolha de metodo de entrega/levantamento no frontend: isso e combinado diretamente com a loja
// (contacto devolvido no proprio Order), por decisao de produto ja fechada.
"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "@/lib/api";
import type { components } from "@/types/api";

export type Store = components["schemas"]["StoreOptionResponse"];
export type Order = components["schemas"]["Order"];
export type OrderRequest = components["schemas"]["OrderRequest"];
export type OrderStatus = components["schemas"]["OrderStatus"];

type PageResponse = components["schemas"]["PageResponse"];
type OrderPage = Omit<PageResponse, "items"> & { items?: Order[] };

export const storesQueryKey = ["stores"] as const;
export const ordersQueryKey = ["orders"] as const;

/** Lojas parceiras ativas, ordenadas por IA - GET /stores (array simples, nao paginado). */
export function useActiveStores() {
  return useQuery({
    queryKey: storesQueryKey,
    queryFn: () => api<Store[]>("/stores"),
  });
}

/** As encomendas do cliente, mais recentes primeiro - GET /me/orders. */
export function useOrders() {
  return useQuery({
    queryKey: ordersQueryKey,
    queryFn: () => api<OrderPage>("/me/orders"),
  });
}

export function useCreateOrder() {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (body: OrderRequest) => api<Order>("/me/orders", { method: "POST", body: JSON.stringify(body) }),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ordersQueryKey });
    },
  });
}

export function useCancelOrder() {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (orderId: number) => api<Order>(`/me/orders/${orderId}/cancel`, { method: "PATCH" }),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ordersQueryKey });
    },
  });
}

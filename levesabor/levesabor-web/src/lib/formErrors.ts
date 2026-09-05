// Traduz os `fieldErrors` técnicos que vêm da API (ex. "ingredients[4].quantity")
// em erros prontos a mostrar junto ao campo certo, sem nunca expor nomes de
// propriedades Java nem índices de array ao utilizador. Pensado para ser
// reaproveitado por qualquer formulário que use `ApiError.fieldErrors`.
import type { ApiFieldError } from "./api";

const ARRAY_FIELD = /^([a-zA-Z]+)\[(\d+)]\.(.+)$/;

export type ResolvedFieldError = {
  /** Nome do campo simples (ex. "name"), ou null quando o erro é de um item de array. */
  simpleField: string | null;
  /** Nome do array (ex. "ingredients"), ou null quando o erro é de um campo simples. */
  arrayField: string | null;
  index: number | null;
  message: string;
};

export function resolveApiFieldErrors(fieldErrors: ApiFieldError[]): ResolvedFieldError[] {
  return fieldErrors.map(({ field, message }) => {
    const match = ARRAY_FIELD.exec(field);
    if (match) {
      const [, arrayField, indexStr] = match;
      return { simpleField: null, arrayField, index: Number(indexStr), message };
    }
    return { simpleField: field, arrayField: null, index: null, message };
  });
}

/** Aplica os erros de campos simples (não-array) por cima de um mapa de erros existente. */
export function applySimpleFieldErrors<E extends Record<string, string | undefined>>(
  resolved: ResolvedFieldError[],
  current: E,
): E {
  const next = { ...current };
  for (const error of resolved) {
    if (error.simpleField) {
      (next as Record<string, string>)[error.simpleField] = error.message;
    }
  }
  return next;
}

/** Agrupa as mensagens de um array técnico (ex. "ingredients") por índice de item. */
export function groupArrayFieldErrors(resolved: ResolvedFieldError[], arrayField: string): Map<number, string[]> {
  const grouped = new Map<number, string[]>();
  for (const error of resolved) {
    if (error.arrayField === arrayField && error.index != null) {
      const messages = grouped.get(error.index) ?? [];
      messages.push(error.message);
      grouped.set(error.index, messages);
    }
  }
  return grouped;
}

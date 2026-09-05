// FE-B03 · BottomSheet — folha inferior mobile; hospedará a proposta de troca de refeição (T-05, plan/SwapSheet.tsx)
// Sem gestos de swipe-down (fora do MVP) — fecha por backdrop click e Escape; entrada via transição CSS.
"use client";

import { useEffect, useRef, useState, type ReactNode } from "react";
import styles from "./BottomSheet.module.css";

export type BottomSheetProps = {
  open: boolean;
  onClose: () => void;
  children: ReactNode;
};

export function BottomSheet({ open, onClose, children }: BottomSheetProps) {
  const sheetRef = useRef<HTMLDivElement>(null);
  const previouslyFocused = useRef<HTMLElement | null>(null);
  const [entered, setEntered] = useState(false);

  // Efeito de abertura/fecho — depende só de `open`. Não pode depender de `onClose`:
  // esse prop é recriado a cada tecla nos formulários que este sheet aloja (ex.
  // IngredientSheet), e se entrasse nas deps o focus() abaixo reexecutava a cada
  // keystroke, roubando o foco do campo de volta para o diálogo.
  useEffect(() => {
    if (!open) {
      setEntered(false);
      return;
    }

    previouslyFocused.current = document.activeElement as HTMLElement | null;
    sheetRef.current?.focus();

    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";

    const frame = requestAnimationFrame(() => setEntered(true));

    return () => {
      cancelAnimationFrame(frame);
      document.body.style.overflow = previousOverflow;
      previouslyFocused.current?.focus();
    };
  }, [open]);

  // Efeito à parte para o Escape — pode depender de `onClose` com segurança, já que
  // recriar o listener não tem efeito colateral visível (ao contrário do focus() acima).
  useEffect(() => {
    if (!open) return;

    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        onClose();
      }
    }

    document.addEventListener("keydown", handleKeyDown);
    return () => {
      document.removeEventListener("keydown", handleKeyDown);
    };
  }, [open, onClose]);

  if (!open) return null;

  return (
    <div className={styles.backdrop} onClick={onClose}>
      <div
        ref={sheetRef}
        className={`${styles.sheet} ${entered ? styles.entered : ""}`}
        role="dialog"
        aria-modal="true"
        tabIndex={-1}
        onClick={(event) => event.stopPropagation()}
      >
        <div className={styles.handle} aria-hidden="true" />
        <div className={styles.content}>{children}</div>
      </div>
    </div>
  );
}

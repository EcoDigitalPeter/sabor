// FE-P04 · dish-gallery-data — 8 pratos da galeria da landing v2, um por momento do dia. Valores de
// kcal/macros são ilustrativos, por porção — mesmo padrão do resto da landing.
import type { Macros } from "@/components/macro-ring/MacroRing";

export type DishGalleryItem = {
  slug: string;
  name: string;
  sensory: string;
  kcal: number;
  minutes: number;
  tag: string;
  macros: Macros;
  note: string;
  /** Caminho em /public — opcional; sem foto, o cartão cai no placeholder em CSS/ícone. */
  image?: string;
};

export const DISH_GALLERY: DishGalleryItem[] = [
  {
    slug: "despertar-tropical",
    name: "Despertar tropical",
    sensory: "Aveia demolhada com chia, manga madura e rodelas de banana.",
    kcal: 380,
    minutes: 10,
    tag: "pequeno-almoço",
    macros: { proteina: 12, carbs: 58, gordura: 9, fibra: 10 },
    note: "Prepara-se na véspera — de manhã, é só abrir e comer.",
    image: "/images/pratos/despertar-tropical.webp",
  },
  {
    slug: "manha-com-energia",
    name: "Manhã com energia",
    sensory: "Omelete de espinafre e tomate, com rúcula e torrada integral.",
    kcal: 360,
    minutes: 15,
    tag: "proteína alta",
    macros: { proteina: 22, carbs: 24, gordura: 20, fibra: 6 },
    note: "Proteína para aguentar a manhã sem fome.",
    image: "/images/pratos/manha-com-energia.webp",
  },
  {
    slug: "equilibrio-no-prato",
    name: "Equilíbrio no prato",
    sensory: "Frango grelhado com arroz e feijão e salada de cenoura e pepino.",
    kcal: 560,
    minutes: 35,
    tag: "completo",
    macros: { proteina: 38, carbs: 52, gordura: 14, fibra: 9 },
    note: "Proteína, hidratos e fibra num só prato.",
    image: "/images/pratos/equilibrio-no-prato.webp",
  },
  {
    slug: "sabores-da-nossa-terra",
    name: "Sabores da nossa terra",
    sensory: "Matapa cremosa com feijão, servida com xima branca.",
    kcal: 520,
    minutes: 45,
    tag: "tradicional",
    macros: { proteina: 16, carbs: 62, gordura: 22, fibra: 12 },
    note: "Fibra alta e energia que dura.",
    image: "/images/pratos/sabores-da-nossa-terra.webp",
  },
  {
    slug: "pausa-crocante",
    name: "Pausa crocante",
    sensory: "Iogurte natural com granola, manga, morangos e mirtilos.",
    kcal: 290,
    minutes: 5,
    tag: "lanche",
    macros: { proteina: 12, carbs: 42, gordura: 8, fibra: 4 },
    note: "Lanche rápido para a pausa da tarde.",
    image: "/images/pratos/pausa-crocante.webp",
  },
  {
    slug: "wrap-leve-saboroso",
    name: "Wrap leve e saboroso",
    sensory: "Wrap de frango desfiado com alface, cenoura e pimento.",
    kcal: 420,
    minutes: 15,
    tag: "para levar",
    macros: { proteina: 28, carbs: 38, gordura: 16, fibra: 5 },
    note: "Fácil de levar para o trabalho.",
    image: "/images/pratos/wrap-leve-saboroso.webp",
  },
  {
    slug: "leveza-ao-anoitecer",
    name: "Leveza ao anoitecer",
    sensory: "Peixe grelhado com puré de batata-doce, brócolos, cenoura e limão.",
    kcal: 470,
    minutes: 30,
    tag: "jantar leve",
    macros: { proteina: 34, carbs: 40, gordura: 16, fibra: 8 },
    note: "Jantar leve, que não pesa antes de dormir.",
    image: "/images/pratos/leveza-ao-anoitecer.webp",
  },
  {
    slug: "conforto-em-cada-colher",
    name: "Conforto em cada colher",
    sensory: "Sopa cremosa de abóbora com frango desfiado e salsa.",
    kcal: 340,
    minutes: 30,
    tag: "conforto",
    macros: { proteina: 22, carbs: 36, gordura: 12, fibra: 6 },
    note: "Aquece e sacia sem pesar.",
    image: "/images/pratos/conforto-em-cada-colher.webp",
  },
];

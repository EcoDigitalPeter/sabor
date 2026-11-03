# Galeria de pratos da landing (secção `#pratos`)

**Onde é usada:** `DishGallery.tsx`, um cartão por prato, dados em `src/components/landing/dish-gallery-data.ts`.

**Origem:** 8 fotografias fornecidas pelo cliente (pasta `esquemas/`, 378×506 px), cortadas para 378×488 px — retiradas ~18 px do fundo, onde havia uma tira residual da imagem seguinte — e convertidas para `.webp`.

**Ficheiros (nome = `slug` em `dish-gallery-data.ts`):**

- `despertar-tropical.webp`
- `manha-com-energia.webp`
- `equilibrio-no-prato.webp`
- `sabores-da-nossa-terra.webp`
- `pausa-crocante.webp`
- `wrap-leve-saboroso.webp`
- `leveza-ao-anoitecer.webp`
- `conforto-em-cada-colher.webp`

Mostradas em 4:5 (`object-fit: cover`). A resolução é baixa para ecrãs retina; se houver originais maiores, substituir mantendo os mesmos nomes.

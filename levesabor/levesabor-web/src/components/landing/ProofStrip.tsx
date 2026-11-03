// FE-P06 · ProofStrip — faixa de prova honesta (produto pré-lançamento, sem testemunhos/contadores
// inventados): só afirmações verificáveis sobre o que o produto É, hoje.
import styles from "./ProofStrip.module.css";

const CLAIMS = [
  "Criado em Moçambique, pensado para o mundo",
  "O teu plano semanal, à medida da tua família",
  "Das refeições à lista de compras, tudo num só lugar",
  "Grátis durante o lançamento",
];

export function ProofStrip() {
  return (
    <div className={styles.strip}>
      {CLAIMS.map((claim) => (
        <p key={claim} className={styles.claim}>
          {claim}
        </p>
      ))}
    </div>
  );
}

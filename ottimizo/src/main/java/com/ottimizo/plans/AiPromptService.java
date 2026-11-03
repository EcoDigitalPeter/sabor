package com.ottimizo.plans;

import com.ottimizo.common.error.ErrorCode;
import com.ottimizo.common.error.ServiceException;
import com.ottimizo.common.security.CurrentUser;
import java.util.IllegalFormatException;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AiPromptService {

    private static final Pattern FORMAT_TOKEN = Pattern.compile("%(?:\\d+\\$)?[-#+ 0,(<]*\\d*(?:\\.\\d+)?([a-zA-Z%])");

    private static final String COPY_GUIDE_EXCERPT = """
        Guia de copy Ottimizzo, resumo relevante:
        - Escreve em portugues europeu, na grafia anterior ao Acordo Ortografico de 1990.
        - Nao limites a marca a um pais, doenca ou tipo de prato; inclui sem prometer o que ainda nao existe.
        - Se falares de saude, cruza tambem objectivos e preferencias.
        - Accoes seguras ou reversiveis devem soar reversiveis, nunca a apagar ou perder.
        - Antes de pedir dados sensiveis ou invulgares, explica em uma frase porque sao precisos.
        - Indicadores de progresso precisam de uma frase curta e encorajadora, nao so um numero.
        - Quantidades e unidades devem soar a compra real de loja/mercado, nao a precisao de laboratorio.
        """;

    private static final String DRAFT_SYSTEM_PROMPT = """
        Es editor de prompts de sistema usados pela Ottimizzo.
        Vais receber o prompt actual, que instrui outro modelo de IA, e um pedido em portugues
        do administrador a explicar o que quer alterar. Reescreve o prompt aplicando o pedido.
        Usa tambem este guia de copy condensado:
        %s

        Mantem exactamente os mesmos placeholders de formatacao do prompt original (%%s, %%d, etc.):
        a mesma quantidade, a mesma ordem e o mesmo tipo. Nunca acrescentes, removas ou reordenes
        placeholders. Se o prompt original terminar com uma instrucao de formato de resposta JSON,
        conserva essa instrucao sem a alterar. O exemplo JSON ilustrativo no fim do prompt e validado
        por um schema estrito a jusante, com nomes de campos obrigatorios fixos; nao removas, renomeies
        nem mudes a estrutura desses campos, apenas melhora a prosa instrucional a volta.
        Responde APENAS com o novo texto do prompt, sem comentarios, sem explicacoes e sem aspas a volta.
        """.formatted(COPY_GUIDE_EXCERPT);

    private final AiPromptRepository prompts;
    private final AiPromptHistoryRepository history;
    private final ChatClient chatClient;

    public AiPromptService(
        AiPromptRepository prompts,
        AiPromptHistoryRepository history,
        ChatClient.Builder chatClientBuilder
    ) {
        this.prompts = prompts;
        this.history = history;
        this.chatClient = chatClientBuilder.build();
    }

    @Transactional(readOnly = true)
    public String getContent(PromptKey key) {
        return getPrompt(key).content();
    }

    @Transactional(readOnly = true)
    public List<AiPromptResponse> list() {
        return prompts.findAll(Sort.by("promptKey")).stream()
            .map(AiPromptResponse::from)
            .toList();
    }

    @Transactional(readOnly = true)
    public AiPromptResponse get(PromptKey key) {
        AiPrompt prompt = getPrompt(key);
        return AiPromptResponse.withHistory(prompt, history.findTop10ByPromptKeyOrderByCreatedAtDesc(key.name()));
    }

    @Transactional(readOnly = true)
    public AiPromptDraftResponse draft(PromptKey key, String instruction) {
        AiPrompt prompt = getPrompt(key);
        String draft = chatClient.prompt()
            .system(DRAFT_SYSTEM_PROMPT)
            .user(draftUserPrompt(key, prompt.content(), instruction))
            .call()
            .content();
        return new AiPromptDraftResponse(key.name(), prompt.content(), draft);
    }

    @Transactional
    public AiPromptResponse approve(PromptKey key, String content, String instruction, CurrentUser actor) {
        validateFormat(key, content);
        AiPrompt prompt = getPrompt(key);
        prompt.updateContent(content, actor.id());
        AiPrompt saved = prompts.save(prompt);
        history.save(new AiPromptHistory(key, content, instruction, actor.id()));
        return AiPromptResponse.from(saved);
    }

    private AiPrompt getPrompt(PromptKey key) {
        return prompts.findById(key.name())
            .orElseThrow(() -> new ServiceException(ErrorCode.LSA005_NOT_FOUND));
    }

    private String draftUserPrompt(PromptKey key, String promptContent, String instruction) {
        String relatedContext = siblingContext(key);
        String relatedSection = relatedContext.isBlank()
            ? ""
            : """

                Contexto de prompts relacionados (nao e o texto a editar, apenas referencia):
                %s
                """.formatted(relatedContext);
        return """
            Prompt actual:
            %s%s

            Pedido do administrador:
            %s
            """.formatted(promptContent, relatedSection, instruction);
    }

    private String siblingContext(PromptKey key) {
        return switch (key) {
            case WEEKLY_POOL_SYSTEM, ADHOC_SYSTEM -> """
                O prompt MEAL_COMPOSITION_RULES e interpolado neste prompt atraves do placeholder %%s.
                Conteudo actual de MEAL_COMPOSITION_RULES:
                %s
                """.formatted(getContent(PromptKey.MEAL_COMPOSITION_RULES));
            case MEAL_COMPOSITION_RULES -> """
                Este conteudo e partilhado: e interpolado tanto em WEEKLY_POOL_SYSTEM como em ADHOC_SYSTEM.
                Evita regras que so facam sentido num desses contextos, salvo se forem claramente gerais.
                """;
            case MEAL_SAFETY_CHECKER_SYSTEM, UNIT_WEIGHT_ESTIMATOR_SYSTEM -> "";
        };
    }

    private void validateFormat(PromptKey key, String content) {
        if (key == PromptKey.MEAL_COMPOSITION_RULES) {
            return;
        }
        List<String> expected = switch (key) {
            case WEEKLY_POOL_SYSTEM -> List.of("d", "d", "d", "d", "s");
            case ADHOC_SYSTEM -> List.of("s");
            case MEAL_COMPOSITION_RULES -> List.of();
            case MEAL_SAFETY_CHECKER_SYSTEM, UNIT_WEIGHT_ESTIMATOR_SYSTEM -> List.of();
        };
        List<String> actual = formatTokens(content);
        if (!actual.equals(expected)) {
            throw invalidPromptFormat();
        }
        try {
            switch (key) {
                case WEEKLY_POOL_SYSTEM -> content.formatted(1, 1, 1, 1, "regras");
                case ADHOC_SYSTEM -> content.formatted("regras");
                case MEAL_COMPOSITION_RULES -> {
                    // Este prompt e' interpolado como argumento de %s noutros prompts, nao formatado directamente.
                }
                case MEAL_SAFETY_CHECKER_SYSTEM, UNIT_WEIGHT_ESTIMATOR_SYSTEM -> {
                    // Sem placeholders -- enviado directamente como system prompt.
                }
            }
        } catch (IllegalFormatException ex) {
            throw invalidPromptFormat();
        }
    }

    private List<String> formatTokens(String content) {
        return FORMAT_TOKEN.matcher(content).results()
            .map(match -> match.group(1))
            .filter(conversion -> !conversion.equals("%") && !conversion.equalsIgnoreCase("n"))
            .toList();
    }

    private ServiceException invalidPromptFormat() {
        return new ServiceException(
            ErrorCode.LSA027_INVALID_PROMPT_FORMAT,
            "O novo texto nao mantem os marcadores de formatacao esperados (%s/%d). Mantem-nos no sitio certo, com a mesma quantidade e ordem."
        );
    }
}

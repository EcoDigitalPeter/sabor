package com.ottimizo.plans;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ottimizo.common.error.ErrorCode;
import com.ottimizo.common.error.ServiceException;
import com.ottimizo.common.security.CurrentUser;
import com.ottimizo.common.security.Role;
import com.ottimizo.common.security.UserContextService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.data.domain.Sort;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class AdminPromptControllerTest {

    @Mock
    private AiPromptRepository prompts;
    @Mock
    private AiPromptHistoryRepository history;
    @Mock
    private UserContextService userContext;
    @Mock
    private ChatClient.Builder chatClientBuilder;
    @Mock
    private ChatClient chatClient;
    @Mock
    private ChatClient.ChatClientRequestSpec requestSpec;
    @Mock
    private ChatClient.CallResponseSpec callResponseSpec;
    @Mock
    private Jwt jwt;

    private AdminPromptController controller;

    private static final CurrentUser ADMIN =
        new CurrentUser(9L, UUID.randomUUID(), "admin@example.com", Role.ADMIN, null);

    @BeforeEach
    void setUp() {
        when(chatClientBuilder.build()).thenReturn(chatClient);
        AiPromptService service = new AiPromptService(prompts, history, chatClientBuilder);
        controller = new AdminPromptController(service, userContext);
    }

    @Test
    void list_returnsAllPrompts() {
        AiPrompt weekly = prompt(PromptKey.WEEKLY_POOL_SYSTEM, "Semanal %d %d %d %d %s");
        AiPrompt adhoc = prompt(PromptKey.ADHOC_SYSTEM, "Ad hoc %s");
        when(prompts.findAll(Sort.by("promptKey"))).thenReturn(List.of(adhoc, weekly));

        var response = controller.list();

        assertThat(response.data()).extracting(AiPromptResponse::promptKey)
            .containsExactly("ADHOC_SYSTEM", "WEEKLY_POOL_SYSTEM");
    }

    @Test
    void getByKey_returnsCurrentPromptWithRecentHistory() {
        AiPrompt current = prompt(PromptKey.ADHOC_SYSTEM, "Actual %s");
        AiPromptHistory previous = new AiPromptHistory(PromptKey.ADHOC_SYSTEM, "Anterior %s", "melhorar", ADMIN.id());
        ReflectionTestUtils.setField(previous, "createdAt", OffsetDateTime.parse("2026-09-20T10:00:00Z"));
        when(prompts.findById("ADHOC_SYSTEM")).thenReturn(Optional.of(current));
        when(history.findTop10ByPromptKeyOrderByCreatedAtDesc("ADHOC_SYSTEM")).thenReturn(List.of(previous));

        var response = controller.get("ADHOC_SYSTEM");

        assertThat(response.data().content()).isEqualTo("Actual %s");
        assertThat(response.data().history()).hasSize(1);
        assertThat(response.data().history().get(0).instruction()).isEqualTo("melhorar");
    }

    @Test
    void draft_callsChatClientAndDoesNotPersist() {
        AiPrompt current = prompt(PromptKey.ADHOC_SYSTEM, "Actual %s");
        AiPrompt rules = prompt(PromptKey.MEAL_COMPOSITION_RULES, "Regras de composicao.");
        when(prompts.findById("ADHOC_SYSTEM")).thenReturn(Optional.of(current));
        when(prompts.findById("MEAL_COMPOSITION_RULES")).thenReturn(Optional.of(rules));
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn("Novo %s");

        var response = controller.draft("ADHOC_SYSTEM", new AiPromptDraftRequest("Mais detalhe nos passos"));

        assertThat(response.data().currentContent()).isEqualTo("Actual %s");
        assertThat(response.data().draftContent()).isEqualTo("Novo %s");
        verify(prompts, never()).save(any());
        verify(history, never()).save(any());
    }

    @Test
    void approve_validContent_updatesPromptAndWritesHistory() {
        AiPrompt current = prompt(PromptKey.WEEKLY_POOL_SYSTEM, "Actual %d %d %d %d %s");
        when(userContext.currentUser(jwt)).thenReturn(ADMIN);
        when(prompts.findById("WEEKLY_POOL_SYSTEM")).thenReturn(Optional.of(current));
        when(prompts.save(any(AiPrompt.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(history.save(any(AiPromptHistory.class))).thenAnswer(invocation -> invocation.getArgument(0));

        var response = controller.approve(
            "WEEKLY_POOL_SYSTEM",
            new AiPromptApproveRequest("Novo %d %d %d %d %s", "aplicar tom mais claro"),
            jwt
        );

        assertThat(response.data().content()).isEqualTo("Novo %d %d %d %d %s");
        assertThat(current.updatedByUserId()).isEqualTo(ADMIN.id());
        verify(prompts).save(current);
        verify(history).save(any(AiPromptHistory.class));
    }

    @Test
    void approve_invalidPlaceholders_rejectsAndDoesNotPersist() {
        when(userContext.currentUser(jwt)).thenReturn(ADMIN);

        assertThatThrownBy(() -> controller.approve(
            "WEEKLY_POOL_SYSTEM",
            new AiPromptApproveRequest("Sem marcadores", "remover placeholders por engano"),
            jwt
        ))
            .isInstanceOf(ServiceException.class)
            .extracting("code")
            .isEqualTo(ErrorCode.LSA027_INVALID_PROMPT_FORMAT);

        verify(prompts, never()).save(any());
        verify(history, never()).save(any());
    }

    private AiPrompt prompt(PromptKey key, String content) {
        AiPrompt prompt = new AiPrompt(key, content);
        ReflectionTestUtils.setField(prompt, "updatedAt", OffsetDateTime.parse("2026-09-20T09:00:00Z"));
        return prompt;
    }
}

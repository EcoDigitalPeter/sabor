package com.ottimizo.plans;

import com.ottimizo.common.api.ApiResponse;
import com.ottimizo.common.security.CurrentUser;
import com.ottimizo.common.security.UserContextService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Gestao administrativa dos prompts de IA. Rota gated a ROLE_ADMIN em {@code SecurityConfig}. */
@RestController
@RequestMapping("/api/v1/admin/ai-prompts")
public class AdminPromptController {

    private final AiPromptService service;
    private final UserContextService userContext;

    public AdminPromptController(AiPromptService service, UserContextService userContext) {
        this.service = service;
        this.userContext = userContext;
    }

    @GetMapping
    public ApiResponse<List<AiPromptResponse>> list() {
        return ApiResponse.success(service.list());
    }

    @GetMapping("/{key}")
    public ApiResponse<AiPromptResponse> get(@PathVariable String key) {
        return ApiResponse.success(service.get(PromptKey.from(key)));
    }

    @PostMapping("/{key}/draft")
    public ApiResponse<AiPromptDraftResponse> draft(
        @PathVariable String key,
        @Valid @RequestBody AiPromptDraftRequest request
    ) {
        return ApiResponse.success(service.draft(PromptKey.from(key), request.instruction()));
    }

    @PostMapping("/{key}/approve")
    public ApiResponse<AiPromptResponse> approve(
        @PathVariable String key,
        @Valid @RequestBody AiPromptApproveRequest request,
        @AuthenticationPrincipal Jwt jwt
    ) {
        CurrentUser actor = userContext.currentUser(jwt);
        return ApiResponse.success(service.approve(PromptKey.from(key), request.content(), request.instruction(), actor));
    }
}

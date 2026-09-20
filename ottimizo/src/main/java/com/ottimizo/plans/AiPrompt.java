package com.ottimizo.plans;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

@Entity
@Table(name = "ai_prompts")
public class AiPrompt {

    @Id
    @Column(name = "prompt_key", length = 60)
    private String promptKey;

    @Column(nullable = false, columnDefinition = "text")
    private String content;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @Column(name = "updated_by_user_id")
    private Long updatedByUserId;

    protected AiPrompt() {
    }

    public AiPrompt(PromptKey promptKey, String content) {
        this.promptKey = promptKey.name();
        this.content = content;
        this.updatedAt = OffsetDateTime.now();
    }

    public void updateContent(String content, Long actorId) {
        this.content = content;
        this.updatedByUserId = actorId;
        this.updatedAt = OffsetDateTime.now();
    }

    public String promptKey() {
        return promptKey;
    }

    public String content() {
        return content;
    }

    public OffsetDateTime updatedAt() {
        return updatedAt;
    }

    public Long updatedByUserId() {
        return updatedByUserId;
    }
}

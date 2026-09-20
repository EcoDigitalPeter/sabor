package com.ottimizo.plans;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

@Entity
@Table(name = "ai_prompt_history")
public class AiPromptHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "prompt_key", length = 60, nullable = false)
    private String promptKey;

    @Column(nullable = false, columnDefinition = "text")
    private String content;

    @Column(columnDefinition = "text")
    private String instruction;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    protected AiPromptHistory() {
    }

    public AiPromptHistory(PromptKey promptKey, String content, String instruction, Long actorId) {
        this.promptKey = promptKey.name();
        this.content = content;
        this.instruction = instruction;
        this.createdByUserId = actorId;
        this.createdAt = OffsetDateTime.now();
    }

    public Long id() {
        return id;
    }

    public String promptKey() {
        return promptKey;
    }

    public String content() {
        return content;
    }

    public String instruction() {
        return instruction;
    }

    public OffsetDateTime createdAt() {
        return createdAt;
    }
}

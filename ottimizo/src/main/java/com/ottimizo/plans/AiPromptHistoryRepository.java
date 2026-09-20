package com.ottimizo.plans;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AiPromptHistoryRepository extends JpaRepository<AiPromptHistory, Long> {

    List<AiPromptHistory> findTop10ByPromptKeyOrderByCreatedAtDesc(String promptKey);
}

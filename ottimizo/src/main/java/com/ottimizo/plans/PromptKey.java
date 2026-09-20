package com.ottimizo.plans;

import com.ottimizo.common.error.ErrorCode;
import com.ottimizo.common.error.ServiceException;
import java.util.Arrays;

public enum PromptKey {
    WEEKLY_POOL_SYSTEM,
    ADHOC_SYSTEM,
    MEAL_COMPOSITION_RULES;

    public static PromptKey from(String value) {
        return Arrays.stream(values())
            .filter(key -> key.name().equals(value))
            .findFirst()
            .orElseThrow(() -> new ServiceException(ErrorCode.LSA005_NOT_FOUND));
    }
}

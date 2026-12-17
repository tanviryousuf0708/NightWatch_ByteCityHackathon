package com.example.demo.engine;

import java.util.Set;

public record CompiledRule(
        String id,
        int priority,
        boolean enabled,
        String outcome,
        String reasonCode,
        boolean freeze,
        boolean stop,
        Set<String> referencedFacts,
        RuleCondition condition,
        String rawText
) {
}

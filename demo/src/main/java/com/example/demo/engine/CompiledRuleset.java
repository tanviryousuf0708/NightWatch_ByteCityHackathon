package com.example.demo.engine;

import java.util.List;

public record CompiledRuleset(
        String version,
        String defaultDecision,
        String defaultReason,
        List<CompiledRule> rules
) {
    public static CompiledRuleset emptyDefault() {
        return new CompiledRuleset("0", "APPROVE", "NONE", List.of());
    }
}
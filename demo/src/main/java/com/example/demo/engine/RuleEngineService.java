package com.example.demo.engine;

import com.example.demo.model.state.SessionState;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class RuleEngineService {

    public record EvaluationResult(
            String decision,
            List<String> reasonCodes,
            List<String> matchedRuleIds,
            boolean shouldFreeze,
            Map<String, Object> facts,
            String explanation
    ) {
    }

    private final FeatureExtractorService featureExtractor;

    public RuleEngineService(FeatureExtractorService featureExtractor) {
        this.featureExtractor = featureExtractor;
    }

    public EvaluationResult evaluate(SessionState session, JsonNode event) {
        CompiledRuleset ruleset = session.getActiveRuleset();
        Map<String, Object> computedCache = new LinkedHashMap<>();

        Set<String> activeGradedFactNames = new LinkedHashSet<>();
        for (CompiledRule rule : ruleset.rules()) {
            if (rule.enabled()) {
                for (String ref : rule.referencedFacts()) {
                    if (FeatureExtractorService.GRADED_FACT_KEYWORDS.contains(ref)) {
                        activeGradedFactNames.add(ref);
                    }
                }
            }
        }

        Map<String, Object> exposedFacts = new LinkedHashMap<>();
        for (String factName : activeGradedFactNames) {
            Object val = featureExtractor.resolveFactOrField(session, event, computedCache, factName);
            exposedFacts.put(factName, val);
        }

        List<String> matchedRuleIds = new ArrayList<>();
        LinkedHashSet<String> reasonCodesSet = new LinkedHashSet<>();
        String matchedDecision = null;
        boolean shouldFreeze = false;

        for (CompiledRule rule : ruleset.rules()) {
            if (!rule.enabled()) {
                continue;
            }
            if (rule.condition().test(session, event, computedCache)) {
                matchedRuleIds.add(rule.id());
                if (!"NONE".equals(rule.reasonCode())) {
                    reasonCodesSet.add(rule.reasonCode());
                }
                matchedDecision = (matchedDecision == null)
                        ? rule.outcome()
                        : mergeDecision(matchedDecision, rule.outcome());
                if ("DECLINE".equals(rule.outcome()) && rule.freeze()) {
                    shouldFreeze = true;
                }
                if (rule.stop()) {
                    break;
                }
            }
        }

        String finalDecision;
        List<String> reasonCodes;
        if (matchedRuleIds.isEmpty()) {
            finalDecision = ruleset.defaultDecision();
            reasonCodes = List.of(ruleset.defaultReason());
        } else {
            finalDecision = matchedDecision;
            reasonCodes = reasonCodesSet.isEmpty() ? List.of("NONE") : List.copyOf(reasonCodesSet);
        }

        String explanation = matchedRuleIds.isEmpty()
                ? finalDecision + " by default (" + ruleset.defaultReason() + "); facts: " + exposedFacts
                : finalDecision + " by " + String.join(", ", matchedRuleIds) + " (" + String.join(", ", reasonCodes) + "); facts: " + exposedFacts;

        return new EvaluationResult(
                finalDecision,
                reasonCodes,
                List.copyOf(matchedRuleIds),
                shouldFreeze,
                exposedFacts,
                explanation
        );
    }

    private String mergeDecision(String current, String incoming) {
        if ("DECLINE".equals(current) || "DECLINE".equals(incoming)) {
            return "DECLINE";
        }
        if ("HOLD".equals(current) || "HOLD".equals(incoming)) {
            return "HOLD";
        }
        return "APPROVE";
    }
}
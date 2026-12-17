package com.example.demo.engine;

import com.example.demo.model.state.SessionState;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

@FunctionalInterface
public interface RuleCondition {
    boolean test(SessionState session, JsonNode event, Map<String, Object> computedFacts);
}
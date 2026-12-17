package com.example.demo.model.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record DecisionResponse(
        String decision,
        @JsonProperty("reason_codes") List<String> reasonCodes,
        @JsonProperty("matched_rules") List<String> matchedRules,
        List<ActionDto> actions,
        @JsonProperty("balance_after") Long balanceAfter,
        Map<String, Object> facts,
        String explanation
) {
    public static DecisionResponse ack() {
        return new DecisionResponse(
                "ACK",
                List.of("NONE"),
                List.of(),
                List.of(),
                null,
                null,
                null
        );
    }

    public static DecisionResponse moneySystemDecision(
            String decision,
            String reasonCode,
            long balanceAfter,
            String explanation
    ) {
        return new DecisionResponse(
                decision,
                List.of(reasonCode),
                List.of(),
                List.of(),
                balanceAfter,
                null,
                explanation
        );
    }
}

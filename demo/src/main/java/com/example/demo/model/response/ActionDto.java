package com.example.demo.model.response;

import com.fasterxml.jackson.annotation.JsonProperty;

public record ActionDto(
        String type,
        @JsonProperty("account_id") String accountId
) {
}

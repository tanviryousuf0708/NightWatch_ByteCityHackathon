package com.example.demo.controller;

import com.example.demo.exception.ErrorCode;
import com.example.demo.exception.NightWatchException;
import com.example.demo.model.response.DecisionResponse;
import com.example.demo.service.SessionManager;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class NightWatchController {

    private final SessionManager sessionManager;
    private final ObjectMapper objectMapper;

    public NightWatchController(SessionManager sessionManager, ObjectMapper objectMapper) {
        this.sessionManager = sessionManager;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of("status", "ok"));
    }

    @PostMapping("/decide")
    public ResponseEntity<DecisionResponse> decide(@RequestBody(required = false) String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            throw new NightWatchException(ErrorCode.MALFORMED_JSON);
        }

        JsonNode payload;
        try {
            payload = objectMapper.readTree(rawBody);
        } catch (JsonProcessingException e) {
            throw new NightWatchException(ErrorCode.MALFORMED_JSON);
        }

        if (payload == null || !payload.isObject()) {
            throw new NightWatchException(ErrorCode.MALFORMED_JSON);
        }

        DecisionResponse response = sessionManager.processEvent(payload);
        return ResponseEntity.ok(response);
    }
}

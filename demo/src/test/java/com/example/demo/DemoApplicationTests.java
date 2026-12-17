package com.example.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class DemoApplicationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void healthEndpointReturnsOk() throws Exception {
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"));
    }

    @Test
    void replayNightZeroIfPresent() throws Exception {
        ClassPathResource resource = new ClassPathResource("Night_Watch_Night_0.json");
        if (!resource.exists()) {
            return;
        }

        JsonNode night0 = objectMapper.readTree(resource.getInputStream());
        Map<Integer, JsonNode> deliveriesBySeq = new LinkedHashMap<>();
        List<JsonNode> deliveries = new ArrayList<>();
        for (JsonNode d : night0.get("deliveries")) {
            deliveries.add(d);
            deliveriesBySeq.put(d.get("event").get("seq").asInt(), d);
        }

        ExecutorService pool = Executors.newFixedThreadPool(8);
        int i = 0;
        while (i < deliveries.size()) {
            JsonNode d = deliveries.get(i);
            String wave = d.has("wave") ? d.get("wave").asText() : "seq";
            if ("ooo".equals(wave) && d.has("block")) {
                int blockIdx = d.get("block").asInt();
                List<JsonNode> blockItems = new ArrayList<>();
                while (i < deliveries.size()
                        && "ooo".equals(deliveries.get(i).path("wave").asText())
                        && deliveries.get(i).path("block").asInt(-1) == blockIdx) {
                    blockItems.add(deliveries.get(i));
                    i++;
                }

                JsonNode waveMeta = night0.get("waves").get(blockIdx);
                List<Future<Void>> futures = new ArrayList<>();
                for (JsonNode seqNode : waveMeta.get("order")) {
                    int targetSeq = seqNode.asInt();
                    JsonNode targetDelivery = deliveriesBySeq.get(targetSeq);
                    futures.add(pool.submit(() -> {
                        sendAndAssert(targetDelivery);
                        return null;
                    }));
                    Thread.sleep(25);
                }
                for (Future<Void> f : futures) {
                    f.get(5, TimeUnit.SECONDS);
                }
            } else {
                sendAndAssert(d);
                i++;
            }
        }
        pool.shutdown();
    }

    @Test
    void verifyIdempotencyValidationHoldsAndFreeze() throws Exception {
        String startPayload = """
                {
                  "session_id": "S-TEST-99",
                  "seq": 1,
                  "ts": "2026-12-10T22:00:00+06:00",
                  "received_at": "2026-12-10T22:00:00+06:00",
                  "type": "SESSION_START",
                  "config": {
                    "night_start": "2026-12-10T22:00:00+06:00",
                    "night_end": "2026-12-11T04:00:00+06:00",
                    "hold_capacity_per_hour": 1,
                    "gap_timeout_ms": 1500,
                    "accounts": [
                      { "account_id": "A-1", "customer_id": "C-1", "balance": 100000 }
                    ],
                    "rules": {
                      "version": "V-1",
                      "default": { "decision": "APPROVE", "reason": "NONE" },
                      "rules": [
                        {
                          "id": "R-FREEZE",
                          "priority": 10,
                          "enabled": true,
                          "text": "If the amount is 60000 Taka or more, decline it as mule activity, freeze the account, and don't check any further rules."
                        },
                        {
                          "id": "R-HOLD",
                          "priority": 20,
                          "enabled": true,
                          "text": "If the amount is 20000 Taka or more, hold it for the analysts as card testing, and keep checking the rest."
                        }
                      ]
                    }
                  }
                }
                """;

        mockMvc.perform(post("/decide").contentType(MediaType.APPLICATION_JSON).content(startPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("ACK"));

        // seq 2: Triggers HOLD (uses the 1 hold slot for hour 22; available balance -> 75000)
        String seq2Hold = """
                {
                  "session_id": "S-TEST-99",
                  "seq": 2,
                  "ts": "2026-12-10T22:05:00+06:00",
                  "received_at": "2026-12-10T22:05:01+06:00",
                  "type": "TRANSFER",
                  "customer": { "id": "C-1", "segment": "SALARIED", "age_band": "26-35", "account_age_days": 500, "last_active_days": 1, "avg_monthly_out": 20000, "home_geo": "Dhaka" },
                  "account_id": "A-1",
                  "amount": 25000,
                  "rail": "NPSB",
                  "device_id": "D-1",
                  "geo": "Dhaka",
                  "counterparty": { "account_id": "X-1", "bank": "BRAC", "name": "Test", "first_seen": "2026-01-01" }
                }
                """;

        mockMvc.perform(post("/decide").contentType(MediaType.APPLICATION_JSON).content(seq2Hold))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("HOLD"))
                .andExpect(jsonPath("$.balance_after").value(75000));

        // Duplicate seq 2 with identical payload -> Idempotent replay
        mockMvc.perform(post("/decide").contentType(MediaType.APPLICATION_JSON).content(seq2Hold))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("HOLD"))
                .andExpect(jsonPath("$.balance_after").value(75000));

        // Duplicate seq 2 with modified amount -> 409 PAYLOAD_MISMATCH
        mockMvc.perform(post("/decide").contentType(MediaType.APPLICATION_JSON).content(seq2Hold.replace("25000", "26000")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("PAYLOAD_MISMATCH"));

        // Invalid seq 3 (missing amount) -> 400 MISSING_FIELD without consuming seq 3
        String invalidSeq3 = """
                {
                  "session_id": "S-TEST-99",
                  "seq": 3,
                  "ts": "2026-12-10T22:10:00+06:00",
                  "received_at": "2026-12-10T22:10:00+06:00",
                  "type": "TRANSFER",
                  "customer": { "id": "C-1", "segment": "SALARIED", "age_band": "26-35", "account_age_days": 500, "last_active_days": 1, "avg_monthly_out": 20000, "home_geo": "Dhaka" },
                  "account_id": "A-1",
                  "rail": "NPSB",
                  "device_id": "D-1",
                  "geo": "Dhaka",
                  "counterparty": { "account_id": "X-1", "bank": "BRAC", "name": "Test", "first_seen": "2026-01-01" }
                }
                """;
        mockMvc.perform(post("/decide").contentType(MediaType.APPLICATION_JSON).content(invalidSeq3))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("MISSING_FIELD"));

        // Valid seq 3: Hold capacity (1/hr) exceeded -> APPROVE with HOLD_CAPACITY_EXCEEDED (balance -> 50000)
        mockMvc.perform(post("/decide").contentType(MediaType.APPLICATION_JSON)
                        .content(seq2Hold.replace("\"seq\": 2", "\"seq\": 3").replace("22:05", "22:10")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("APPROVE"))
                .andExpect(jsonPath("$.reason_codes[0]").value("HOLD_CAPACITY_EXCEEDED"))
                .andExpect(jsonPath("$.balance_after").value(50000));

        // seq 4: Analyst FRAUD verdict on seq 2 releases the 25000 hold (available balance -> 75000)
        String verdictSeq4 = """
                {
                  "session_id": "S-TEST-99",
                  "seq": 4,
                  "ts": "2026-12-10T22:15:00+06:00",
                  "received_at": "2026-12-10T22:15:00+06:00",
                  "type": "ANALYST_VERDICT",
                  "ref_seq": 2,
                  "verdict": "FRAUD"
                }
                """;
        mockMvc.perform(post("/decide").contentType(MediaType.APPLICATION_JSON).content(verdictSeq4))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("ACK"));

        // seq 5: Amount 65000 triggers DECLINE + FREEZE
        mockMvc.perform(post("/decide").contentType(MediaType.APPLICATION_JSON)
                        .content(seq2Hold.replace("\"seq\": 2", "\"seq\": 5").replace("22:05", "22:20").replace("25000", "65000")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("DECLINE"))
                .andExpect(jsonPath("$.actions[0].type").value("FREEZE"))
                .andExpect(jsonPath("$.balance_after").value(75000));

        // seq 6: Subsequent outgoing event hits ACCOUNT_FROZEN at step 2
        mockMvc.perform(post("/decide").contentType(MediaType.APPLICATION_JSON)
                        .content(seq2Hold.replace("\"seq\": 2", "\"seq\": 6").replace("22:05", "22:25").replace("25000", "1000")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("DECLINE"))
                .andExpect(jsonPath("$.reason_codes[0]").value("ACCOUNT_FROZEN"));
    }

    private void sendAndAssert(JsonNode delivery) throws Exception {
        String eventJson = objectMapper.writeValueAsString(delivery.get("event"));
        int expectedStatus = delivery.get("status").asInt();
        JsonNode expectedBody = delivery.get("body");

        MvcResult result = mockMvc.perform(post("/decide")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(eventJson))
                .andExpect(status().is(expectedStatus))
                .andReturn();

        JsonNode actualBody = objectMapper.readTree(result.getResponse().getContentAsString());
        assertEquals(expectedBody.get("decision"), actualBody.get("decision"));
        assertEquals(expectedBody.get("reason_codes"), actualBody.get("reason_codes"));
        assertEquals(expectedBody.get("matched_rules"), actualBody.get("matched_rules"));
        assertEquals(expectedBody.get("actions"), actualBody.get("actions"));
        if (expectedBody.has("balance_after")) {
            assertEquals(expectedBody.get("balance_after"), actualBody.get("balance_after"));
        }
        if (expectedBody.has("facts")) {
            assertEquals(expectedBody.get("facts"), actualBody.get("facts"));
        }
    }
}
//https://www.google.com/search?q=https://night-watch-byteme-production-7c1ce8e7.up.railway.app/health
//https://night-watch-byteme-production-7c1ce8e7.up.railway.app/decide
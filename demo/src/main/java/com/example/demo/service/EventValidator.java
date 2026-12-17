package com.example.demo.service;

import com.example.demo.exception.ErrorCode;
import com.example.demo.exception.NightWatchException;
import com.example.demo.model.state.SessionState;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;

@Service
public class EventValidator {

    private static final Set<String> VALID_TYPES = Set.of(
            "ANALYST_VERDICT",
            "BENEFICIARY_ADD",
            "BILL_PAY",
            "CARD_TXN",
            "DEVICE_CHANGE",
            "LOGIN",
            "MFS_CASHOUT",
            "PASSWORD_RESET",
            "REMITTANCE_IN",
            "RULES_UPDATE",
            "SALARY_CREDIT",
            "SESSION_END",
            "SESSION_START",
            "SIM_SWAP",
            "TRANSFER"
    );

    private static final Set<String> VALID_RAILS = Set.of("NPSB", "BEFTN", "RTGS", "INTERNAL");
    private static final Set<String> VALID_ENTRY_MODES = Set.of("ONLINE", "POS");
    private static final Set<String> VALID_VERDICTS = Set.of("FRAUD", "LEGIT");
    private static final Set<String> VALID_SEGMENTS = Set.of(
            "STUDENT", "SALARIED", "BUSINESS", "ELDERLY", "EXPAT_FAMILY", "GENERAL"
    );
    private static final Set<String> VALID_AGE_BANDS = Set.of(
            "18-25", "26-35", "36-45", "46-59", "60+"
    );

    public void validateEnvelope(JsonNode root) {
        requireNonNullField(root, "session_id");
        requireNonNullField(root, "seq");
        requireNonNullField(root, "type");
        requireNonNullField(root, "ts");
        requireNonNullField(root, "received_at");

        if (!root.get("session_id").isTextual() || root.get("session_id").asText().isBlank()) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        if (!root.get("seq").isIntegralNumber() || root.get("seq").asInt() < 1) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        if (!root.get("type").isTextual()) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        String type = root.get("type").asText();
        if (!VALID_TYPES.contains(type)) {
            throw new NightWatchException(ErrorCode.UNKNOWN_TYPE);
        }

        OffsetDateTime ts = parseTimestamp(root.get("ts"));
        OffsetDateTime receivedAt = parseTimestamp(root.get("received_at"));
        if (receivedAt.isBefore(ts)) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
    }

    public void validateEventFields(JsonNode event, SessionState session) {
        String type = event.get("type").asText();

        switch (type) {
            case "SESSION_START" -> validateSessionStart(event);
            case "SESSION_END" -> { /* Envelope only */ }
            case "RULES_UPDATE" -> {
                requireNonNullField(event, "rules");
                if (!event.get("rules").isObject()) {
                    throw new NightWatchException(ErrorCode.INVALID_FIELD);
                }
            }
            case "ANALYST_VERDICT" -> {
                requireNonNullField(event, "ref_seq");
                requireNonNullField(event, "verdict");
                if (!event.get("ref_seq").isIntegralNumber() || event.get("ref_seq").asInt() < 1) {
                    throw new NightWatchException(ErrorCode.INVALID_FIELD);
                }
                String verdict = requireString(event, "verdict");
                if (!VALID_VERDICTS.contains(verdict)) {
                    throw new NightWatchException(ErrorCode.INVALID_FIELD);
                }
            }
            case "SIM_SWAP" -> validateCustomer(event);
            case "LOGIN" -> {
                validateCustomer(event);
                requireString(event, "device_id");
                requireString(event, "geo");
                requireNonNullField(event, "success");
                if (!event.get("success").isBoolean()) {
                    throw new NightWatchException(ErrorCode.INVALID_FIELD);
                }
            }
            case "DEVICE_CHANGE" -> {
                validateCustomer(event);
                requireString(event, "old_device_id");
                requireString(event, "new_device_id");
            }
            case "PASSWORD_RESET" -> {
                validateCustomer(event);
                requireString(event, "device_id");
                requireString(event, "method");
            }
            case "BENEFICIARY_ADD" -> {
                validateCustomer(event);
                requireNonNullField(event, "beneficiary");
                JsonNode ben = event.get("beneficiary");
                if (!ben.isObject()) {
                    throw new NightWatchException(ErrorCode.INVALID_FIELD);
                }
                requireString(ben, "account_id");
                requireString(ben, "bank");
                requireString(ben, "name");
            }
            case "SALARY_CREDIT" -> {
                validateCustomer(event);
                validateAccountAndAmount(event, session);
                requireString(event, "source");
            }
            case "REMITTANCE_IN" -> {
                validateCustomer(event);
                validateAccountAndAmount(event, session);
                requireString(event, "source_country");
            }
            case "BILL_PAY" -> {
                validateCustomer(event);
                validateAccountAndAmount(event, session);
                requireString(event, "biller_category");
            }
            case "CARD_TXN" -> {
                validateCustomer(event);
                validateAccountAndAmount(event, session);
                requireString(event, "card_id");
                String entryMode = requireString(event, "entry_mode");
                if (!VALID_ENTRY_MODES.contains(entryMode)) {
                    throw new NightWatchException(ErrorCode.INVALID_FIELD);
                }
                requireNonNullField(event, "merchant");
                JsonNode merchant = event.get("merchant");
                if (!merchant.isObject()) {
                    throw new NightWatchException(ErrorCode.INVALID_FIELD);
                }
                requireString(merchant, "id");
                requireString(merchant, "category");
                requireString(merchant, "country");
            }
            case "MFS_CASHOUT" -> {
                validateCustomer(event);
                validateAccountAndAmount(event, session);
                requireString(event, "agent_id");
                requireString(event, "geo");
                validateOptionalMemo(event);
            }
            case "TRANSFER" -> {
                validateCustomer(event);
                validateAccountAndAmount(event, session);
                String rail = requireString(event, "rail");
                if (!VALID_RAILS.contains(rail)) {
                    throw new NightWatchException(ErrorCode.INVALID_FIELD);
                }
                requireString(event, "device_id");
                requireString(event, "geo");
                validateOptionalMemo(event);

                requireNonNullField(event, "counterparty");
                JsonNode cp = event.get("counterparty");
                if (!cp.isObject()) {
                    throw new NightWatchException(ErrorCode.INVALID_FIELD);
                }
                String cpAccountId = requireString(cp, "account_id");
                requireString(cp, "bank");
                requireString(cp, "name");
                if (!cp.has("first_seen")) {
                    throw new NightWatchException(ErrorCode.MISSING_FIELD);
                }
                if (!cp.get("first_seen").isNull()) {
                    if (!cp.get("first_seen").isTextual()) {
                        throw new NightWatchException(ErrorCode.INVALID_FIELD);
                    }
                    try {
                        LocalDate.parse(cp.get("first_seen").asText());
                    } catch (DateTimeParseException e) {
                        throw new NightWatchException(ErrorCode.INVALID_FIELD);
                    }
                }
                if ("INTERNAL".equals(rail) && !session.getAccounts().containsKey(cpAccountId)) {
                    throw new NightWatchException(ErrorCode.UNKNOWN_ACCOUNT);
                }
            }
        }
    }

    private void validateSessionStart(JsonNode event) {
        if (event.get("seq").asInt() != 1) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        requireNonNullField(event, "config");
        JsonNode config = event.get("config");
        if (!config.isObject()) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        requireNonNullField(config, "night_start");
        requireNonNullField(config, "night_end");
        requireNonNullField(config, "hold_capacity_per_hour");
        requireNonNullField(config, "gap_timeout_ms");
        requireNonNullField(config, "accounts");
        requireNonNullField(config, "rules");

        parseTimestamp(config.get("night_start"));
        parseTimestamp(config.get("night_end"));

        if (!config.get("hold_capacity_per_hour").isIntegralNumber() || config.get("hold_capacity_per_hour").asInt() < 0) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        if (!config.get("gap_timeout_ms").isIntegralNumber() || config.get("gap_timeout_ms").asLong() <= 0) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        if (!config.get("accounts").isArray() || !config.get("rules").isObject()) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        for (JsonNode acc : config.get("accounts")) {
            if (!acc.isObject()) {
                throw new NightWatchException(ErrorCode.INVALID_FIELD);
            }
            requireString(acc, "account_id");
            requireString(acc, "customer_id");
            requireNonNullField(acc, "balance");
            if (!acc.get("balance").isIntegralNumber() || acc.get("balance").asLong() < 0) {
                throw new NightWatchException(ErrorCode.INVALID_FIELD);
            }
        }
    }

    private void validateCustomer(JsonNode event) {
        requireNonNullField(event, "customer");
        JsonNode c = event.get("customer");
        if (!c.isObject()) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        requireString(c, "id");
        String segment = requireString(c, "segment");
        if (!VALID_SEGMENTS.contains(segment)) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        String ageBand = requireString(c, "age_band");
        if (!VALID_AGE_BANDS.contains(ageBand)) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        requireNonNegativeInt(c, "account_age_days");
        requireNonNegativeInt(c, "last_active_days");
        requireNonNegativeLong(c, "avg_monthly_out");
        requireString(c, "home_geo");
    }

    private void validateAccountAndAmount(JsonNode event, SessionState session) {
        String accountId = requireString(event, "account_id");
        if (!session.getAccounts().containsKey(accountId)) {
            throw new NightWatchException(ErrorCode.UNKNOWN_ACCOUNT);
        }
        requireNonNullField(event, "amount");
        if (!event.get("amount").isIntegralNumber() || event.get("amount").asLong() <= 0) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
    }

    private void validateOptionalMemo(JsonNode event) {
        if (event.has("memo") && !event.get("memo").isNull() && !event.get("memo").isTextual()) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
    }

    private void requireNonNullField(JsonNode node, String field) {
        if (!node.has(field) || node.get(field).isNull()) {
            throw new NightWatchException(ErrorCode.MISSING_FIELD);
        }
    }

    private String requireString(JsonNode node, String field) {
        requireNonNullField(node, field);
        if (!node.get(field).isTextual() || node.get(field).asText().isBlank()) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        return node.get(field).asText();
    }

    private void requireNonNegativeInt(JsonNode node, String field) {
        requireNonNullField(node, field);
        if (!node.get(field).isIntegralNumber() || node.get(field).asInt() < 0) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
    }

    private void requireNonNegativeLong(JsonNode node, String field) {
        requireNonNullField(node, field);
        if (!node.get(field).isIntegralNumber() || node.get(field).asLong() < 0) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
    }

    private OffsetDateTime parseTimestamp(JsonNode tsNode) {
        if (!tsNode.isTextual()) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
        try {
            return OffsetDateTime.parse(tsNode.asText());
        } catch (DateTimeParseException e) {
            throw new NightWatchException(ErrorCode.INVALID_FIELD);
        }
    }
}

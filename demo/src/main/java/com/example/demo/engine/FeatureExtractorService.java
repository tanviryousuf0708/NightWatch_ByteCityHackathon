package com.example.demo.engine;

import com.example.demo.model.state.AccountState;
import com.example.demo.model.state.SessionState;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class FeatureExtractorService {

    private static final ZoneOffset DHAKA_OFFSET = ZoneOffset.ofHours(6);
    private static final Set<String> OUTGOING_TYPES = Set.of("TRANSFER", "MFS_CASHOUT", "CARD_TXN", "BILL_PAY");

    public static final Set<String> GRADED_FACT_KEYWORDS = Set.of(
            "account.balance",
            "txn.hour",
            "txn.geo_is_home",
            "txn.amount_pct_of_monthly_avg",
            "counterparty.is_new",
            "counterparty.first_seen_days",
            "counterparty.confirmed_fraud",
            "counterparty.mins_since_beneficiary_add",
            "f.agents_90m",
            "f.bills_20m",
            "f.card_30m",
            "f.card_cnt_5m",
            "f.card_count_10m",
            "f.card_max_120m",
            "f.card_max_30m",
            "f.card_txn_15m",
            "f.cash_count_60m",
            "f.cash_max_45m",
            "f.cashouts_10m",
            "f.cp_senders_30m",
            "f.cust_amt_60m",
            "f.dev_big_60m",
            "f.dev_fail_30m",
            "f.dev_people_60m",
            "f.devices_60m",
            "f.failed_25m",
            "f.failed_logins_20m",
            "f.failed_logins_30m",
            "f.failed_logins_45m",
            "f.failed_logins_60m",
            "f.last_memo",
            "f.last_out_memo",
            "f.last_reset_method",
            "f.mins_since_device_change",
            "f.mins_since_fail",
            "f.mins_since_login",
            "f.mins_since_out",
            "f.mins_since_reset",
            "f.mins_since_sim_swap",
            "f.new_device",
            "f.out_cnt_60m",
            "f.out_count_10m",
            "f.out_count_15m",
            "f.out_count_20m",
            "f.out_count_25m",
            "f.out_count_30m",
            "f.out_new_sum_90m",
            "f.out_sum_30m_inc",
            "f.out_sum_15m",
            "f.out_sum_30m",
            "f.out_sum_60m",
            "f.out_sum_90m",
            "f.payers_60m",
            "f.senders_15m",
            "f.senders_to_cp_60m",
            "f.small_card_10m",
            "f.tr_max_60m"
    );

    public Object resolveFactOrField(SessionState session, JsonNode event, Map<String, Object> cache, String key) {
        if (key == null) {
            return null;
        }
        if (key.startsWith("event.")) {
            return resolveEventField(event, key.substring("event.".length()));
        }
        if (cache.containsKey(key)) {
            return cache.get(key);
        }
        Object val = computeKeywordValue(session, event, key);
        cache.put(key, val);
        return val;
    }

    private Object resolveEventField(JsonNode event, String dottedPath) {
        String[] parts = dottedPath.split("\\.");
        JsonNode cur = event;
        for (String part : parts) {
            if (cur == null || !cur.isObject() || !cur.has(part)) {
                return null;
            }
            cur = cur.get(part);
        }
        if (cur == null || cur.isNull() || cur.isArray() || cur.isObject()) {
            return null;
        }
        if (cur.isBoolean()) return cur.asBoolean();
        if (cur.isIntegralNumber()) return cur.asLong();
        if (cur.isTextual()) return cur.asText();
        return null;
    }

    private Object computeKeywordValue(SessionState session, JsonNode event, String key) {
        String type = event.get("type").asText();
        OffsetDateTime currentTs = OffsetDateTime.parse(event.get("ts").asText()).withOffsetSameInstant(DHAKA_OFFSET);

        String accountId = textOrNull(event, "account_id");
        String customerId = (event.hasNonNull("customer") && event.get("customer").isObject())
                ? textOrNull(event.get("customer"), "id")
                : null;
        String cardId = textOrNull(event, "card_id");
        String deviceId = textOrNull(event, "device_id");
        String cpAccountId = (event.hasNonNull("counterparty") && event.get("counterparty").isObject())
                ? textOrNull(event.get("counterparty"), "account_id")
                : null;

        return switch (key) {
            case "account.balance" -> {
                if (!OUTGOING_TYPES.contains(type) || accountId == null) yield null;
                AccountState acc = session.getAccounts().get(accountId);
                yield acc != null ? acc.getAvailableBalance() : null;
            }
            case "txn.hour" -> OUTGOING_TYPES.contains(type) ? (long) currentTs.getHour() : null;
            case "txn.geo_is_home" -> {
                if (!OUTGOING_TYPES.contains(type)) yield null;
                String geo = textOrNull(event, "geo");
                if (geo == null || !event.hasNonNull("customer")) yield null;
                String homeGeo = textOrNull(event.get("customer"), "home_geo");
                yield homeGeo != null ? geo.equals(homeGeo) : null;
            }
            case "txn.amount_pct_of_monthly_avg" -> {
                if (!OUTGOING_TYPES.contains(type) || !event.hasNonNull("amount") || !event.hasNonNull("customer")) {
                    yield null;
                }
                long amount = event.get("amount").asLong();
                long avgMonthlyOut = event.get("customer").get("avg_monthly_out").asLong();
                yield Math.floorDiv(amount * 100L, Math.max(1L, avgMonthlyOut));
            }
            case "counterparty.is_new" -> {
                if (!"TRANSFER".equals(type) || !event.hasNonNull("counterparty")) yield null;
                JsonNode cp = event.get("counterparty");
                yield !cp.has("first_seen") || cp.get("first_seen").isNull();
            }
            case "counterparty.first_seen_days" -> {
                if (!"TRANSFER".equals(type) || !event.hasNonNull("counterparty")) yield null;
                JsonNode cp = event.get("counterparty");
                if (!cp.hasNonNull("first_seen")) yield null;
                LocalDate firstSeenDate = LocalDate.parse(cp.get("first_seen").asText());
                yield ChronoUnit.DAYS.between(firstSeenDate, currentTs.toLocalDate());
            }
            case "counterparty.confirmed_fraud" -> {
                if (!"TRANSFER".equals(type) || cpAccountId == null) yield null;
                yield session.getConfirmedFraudCounterparties().contains(cpAccountId);
            }
            case "counterparty.mins_since_beneficiary_add" -> {
                if (!"TRANSFER".equals(type) || customerId == null || cpAccountId == null) yield null;
                yield minsSinceBeneficiaryAdd(session, customerId, cpAccountId, currentTs);
            }
            case "f.agents_90m" -> {
                if (accountId == null) yield null;
                Set<Object> distinctAgents = new HashSet<>();
                for (JsonNode past : session.getEventHistory()) {
                    if ("MFS_CASHOUT".equals(past.get("type").asText())
                            && accountId.equals(textOrNull(past, "account_id"))
                            && inWindow(past, currentTs, 90)) {
                        Object agentVal = typedValue(past.get("agent_id"));
                        if (agentVal != null) distinctAgents.add(agentVal);
                    }
                }
                if ("MFS_CASHOUT".equals(type)) {
                    Object curAgent = typedValue(event.get("agent_id"));
                    if (curAgent != null) distinctAgents.add(curAgent);
                }
                yield (long) distinctAgents.size();
            }
            case "f.bills_20m" -> accountId == null ? null : countAccountEvents(session, accountId, Set.of("BILL_PAY"), currentTs, 20);
            case "f.card_30m" -> cardId == null ? null : countCardEvents(session, cardId, currentTs, 30, false);
            case "f.card_cnt_5m" -> cardId == null ? null : countCardEvents(session, cardId, currentTs, 5, false);
            case "f.card_count_10m" -> cardId == null ? null : countCardEvents(session, cardId, currentTs, 10, false);
            case "f.card_txn_15m" -> cardId == null ? null : countCardEvents(session, cardId, currentTs, 15, false);
            case "f.small_card_10m" -> cardId == null ? null : countCardEvents(session, cardId, currentTs, 10, true);
            case "f.card_max_120m" -> cardId == null ? null : maxCardAmount(session, event, cardId, currentTs, 120, true);
            case "f.card_max_30m" -> cardId == null ? null : maxCardAmount(session, event, cardId, currentTs, 30, false);
            case "f.cash_count_60m" -> customerId == null ? null : countCustomerEvents(session, customerId, Set.of("MFS_CASHOUT"), currentTs, 60, false);
            case "f.cash_max_45m" -> accountId == null ? null : maxAccountAmount(session, accountId, Set.of("MFS_CASHOUT"), currentTs, 45);
            case "f.cashouts_10m" -> accountId == null ? null : countAccountEvents(session, accountId, Set.of("MFS_CASHOUT"), currentTs, 10);
            case "f.cp_senders_30m" -> cpAccountId == null ? null : countDistinctCpSenders(session, event, cpAccountId, currentTs, 30, true);
            case "f.payers_60m" -> cpAccountId == null ? null : countDistinctCpSenders(session, event, cpAccountId, currentTs, 60, false);
            case "f.senders_15m" -> cpAccountId == null ? null : countDistinctCpSenders(session, event, cpAccountId, currentTs, 15, true);
            case "f.senders_to_cp_60m" -> cpAccountId == null ? null : countDistinctCpSenders(session, event, cpAccountId, currentTs, 60, true);
            case "f.cust_amt_60m" -> customerId == null ? null : sumCustomerAmount(session, customerId, Set.of("TRANSFER", "LOGIN"), currentTs, 60);
            case "f.dev_big_60m" -> deviceId == null ? null : countDeviceBigEvents(session, deviceId, currentTs, 60);
            case "f.dev_fail_30m" -> deviceId == null ? null : countDeviceFailedLogins(session, deviceId, currentTs, 30);
            case "f.dev_people_60m" -> deviceId == null ? null : countDeviceDistinctCustomers(session, deviceId, currentTs, 60);
            case "f.devices_60m" -> customerId == null ? null : countCustomerDistinctDevices(session, customerId, currentTs, 60);
            case "f.failed_25m" -> customerId == null ? null : countCustomerEvents(session, customerId, Set.of("LOGIN"), currentTs, 25, true);
            case "f.failed_logins_20m" -> customerId == null ? null : countCustomerEvents(session, customerId, Set.of("LOGIN"), currentTs, 20, true);
            case "f.failed_logins_30m" -> customerId == null ? null : countCustomerEvents(session, customerId, Set.of("LOGIN"), currentTs, 30, true);
            case "f.failed_logins_45m" -> customerId == null ? null : countCustomerEvents(session, customerId, Set.of("LOGIN"), currentTs, 45, true);
            case "f.failed_logins_60m" -> customerId == null ? null : countCustomerEvents(session, customerId, Set.of("LOGIN"), currentTs, 60, true);
            case "f.last_memo" -> accountId == null ? null : latestAccountTextField(session, accountId, Set.of("TRANSFER"), "memo");
            case "f.last_out_memo" -> accountId == null ? null : latestAccountTextField(session, accountId, Set.of("TRANSFER", "MFS_CASHOUT"), "memo");
            case "f.last_reset_method" -> customerId == null ? null : latestCustomerTextField(session, customerId, "PASSWORD_RESET", "method");
            case "f.new_device" -> customerId == null ? null : latestCustomerTextField(session, customerId, "DEVICE_CHANGE", "new_device_id");
            case "f.mins_since_device_change" -> customerId == null ? null : minsSinceCustomerEvent(session, customerId, "DEVICE_CHANGE", null, currentTs);
            case "f.mins_since_fail" -> customerId == null ? null : minsSinceCustomerEvent(session, customerId, "LOGIN", Boolean.FALSE, currentTs);
            case "f.mins_since_login" -> customerId == null ? null : minsSinceCustomerEvent(session, customerId, "LOGIN", Boolean.TRUE, currentTs);
            case "f.mins_since_out" -> accountId == null ? null : minsSinceAccountOut(session, accountId, currentTs);
            case "f.mins_since_reset" -> customerId == null ? null : minsSinceCustomerEvent(session, customerId, "PASSWORD_RESET", null, currentTs);
            case "f.mins_since_sim_swap" -> customerId == null ? null : minsSinceCustomerEvent(session, customerId, "SIM_SWAP", null, currentTs);
            case "f.out_cnt_60m" -> accountId == null ? null : countAccountEvents(session, accountId, OUTGOING_TYPES, currentTs, 60);
            case "f.out_count_10m" -> accountId == null ? null : countAccountEvents(session, accountId, OUTGOING_TYPES, currentTs, 10);
            case "f.out_count_15m" -> accountId == null ? null : countAccountEvents(session, accountId, OUTGOING_TYPES, currentTs, 15);
            case "f.out_count_20m" -> accountId == null ? null : countAccountEvents(session, accountId, OUTGOING_TYPES, currentTs, 20);
            case "f.out_count_25m" -> accountId == null ? null : countAccountEvents(session, accountId, OUTGOING_TYPES, currentTs, 25);
            case "f.out_count_30m" -> accountId == null ? null : countAccountEvents(session, accountId, OUTGOING_TYPES, currentTs, 30);
            case "f.out_new_sum_90m" -> accountId == null ? null : sumNewPayeeTransfers(session, accountId, currentTs, 90);
            case "f.out_sum_30m_inc" -> accountId == null ? null : sumAccountOut(session, event, accountId, currentTs, 30, true);
            case "f.out_sum_15m" -> accountId == null ? null : sumAccountOut(session, event, accountId, currentTs, 15, false);
            case "f.out_sum_30m" -> accountId == null ? null : sumAccountOut(session, event, accountId, currentTs, 30, false);
            case "f.out_sum_60m" -> accountId == null ? null : sumAccountOut(session, event, accountId, currentTs, 60, false);
            case "f.out_sum_90m" -> accountId == null ? null : sumAccountOut(session, event, accountId, currentTs, 90, false);
            case "f.tr_max_60m" -> accountId == null ? null : maxAccountAmount(session, accountId, Set.of("TRANSFER"), currentTs, 60);
            default -> null;
        };
    }

    private boolean inWindow(JsonNode past, OffsetDateTime currentTs, long windowMinutes) {
        OffsetDateTime pastTs = OffsetDateTime.parse(past.get("ts").asText());
        long secs = Duration.between(pastTs, currentTs).getSeconds();
        return secs >= 0 && secs <= windowMinutes * 60L;
    }

    private long countAccountEvents(SessionState session, String accountId, Set<String> types, OffsetDateTime currentTs, long windowMins) {
        long count = 0;
        for (JsonNode past : session.getEventHistory()) {
            if (types.contains(past.get("type").asText())
                    && accountId.equals(textOrNull(past, "account_id"))
                    && inWindow(past, currentTs, windowMins)) {
                count++;
            }
        }
        return count;
    }

    private long countCardEvents(SessionState session, String cardId, OffsetDateTime currentTs, long windowMins, boolean max100Only) {
        long count = 0;
        for (JsonNode past : session.getEventHistory()) {
            if ("CARD_TXN".equals(past.get("type").asText())
                    && cardId.equals(textOrNull(past, "card_id"))
                    && inWindow(past, currentTs, windowMins)) {
                if (!max100Only || (past.hasNonNull("amount") && past.get("amount").asLong() <= 100L)) {
                    count++;
                }
            }
        }
        return count;
    }

    private Long maxCardAmount(SessionState session, JsonNode currentEvent, String cardId, OffsetDateTime currentTs, long windowMins, boolean includeCurrent) {
        Long max = null;
        for (JsonNode past : session.getEventHistory()) {
            if ("CARD_TXN".equals(past.get("type").asText())
                    && cardId.equals(textOrNull(past, "card_id"))
                    && inWindow(past, currentTs, windowMins)
                    && past.hasNonNull("amount")) {
                long amt = past.get("amount").asLong();
                max = (max == null) ? amt : Math.max(max, amt);
            }
        }
        if (includeCurrent && "CARD_TXN".equals(currentEvent.get("type").asText()) && currentEvent.hasNonNull("amount")) {
            long amt = currentEvent.get("amount").asLong();
            max = (max == null) ? amt : Math.max(max, amt);
        }
        return max;
    }

    private Long maxAccountAmount(SessionState session, String accountId, Set<String> types, OffsetDateTime currentTs, long windowMins) {
        Long max = null;
        for (JsonNode past : session.getEventHistory()) {
            if (types.contains(past.get("type").asText())
                    && accountId.equals(textOrNull(past, "account_id"))
                    && inWindow(past, currentTs, windowMins)
                    && past.hasNonNull("amount")) {
                long amt = past.get("amount").asLong();
                max = (max == null) ? amt : Math.max(max, amt);
            }
        }
        return max;
    }

    private long countCustomerEvents(SessionState session, String customerId, Set<String> types, OffsetDateTime currentTs, long windowMins, boolean failedLoginOnly) {
        long count = 0;
        for (JsonNode past : session.getEventHistory()) {
            if (types.contains(past.get("type").asText())
                    && customerId.equals(customerIdOf(past))
                    && inWindow(past, currentTs, windowMins)) {
                if (!failedLoginOnly || (past.hasNonNull("success") && !past.get("success").asBoolean())) {
                    count++;
                }
            }
        }
        return count;
    }

    private long countDistinctCpSenders(SessionState session, JsonNode currentEvent, String cpAccountId, OffsetDateTime currentTs, long windowMins, boolean includeCurrent) {
        Set<Object> senders = new HashSet<>();
        for (JsonNode past : session.getEventHistory()) {
            if ("TRANSFER".equals(past.get("type").asText())
                    && cpAccountId.equals(counterpartyAccountOf(past))
                    && inWindow(past, currentTs, windowMins)) {
                Object acc = typedValue(past.get("account_id"));
                if (acc != null) senders.add(acc);
            }
        }
        if (includeCurrent && "TRANSFER".equals(currentEvent.get("type").asText())) {
            Object acc = typedValue(currentEvent.get("account_id"));
            if (acc != null) senders.add(acc);
        }
        return senders.size();
    }

    private long sumCustomerAmount(SessionState session, String customerId, Set<String> types, OffsetDateTime currentTs, long windowMins) {
        long sum = 0;
        for (JsonNode past : session.getEventHistory()) {
            if (types.contains(past.get("type").asText())
                    && customerId.equals(customerIdOf(past))
                    && inWindow(past, currentTs, windowMins)
                    && past.hasNonNull("amount")
                    && past.get("amount").isIntegralNumber()) {
                sum += past.get("amount").asLong();
            }
        }
        return sum;
    }

    private long countDeviceBigEvents(SessionState session, String deviceId, OffsetDateTime currentTs, long windowMins) {
        long count = 0;
        for (JsonNode past : session.getEventHistory()) {
            String t = past.get("type").asText();
            if (("TRANSFER".equals(t) || "MFS_CASHOUT".equals(t))
                    && deviceId.equals(textOrNull(past, "device_id"))
                    && inWindow(past, currentTs, windowMins)
                    && past.hasNonNull("amount")
                    && past.get("amount").asLong() >= 10000L) {
                count++;
            }
        }
        return count;
    }

    private long countDeviceFailedLogins(SessionState session, String deviceId, OffsetDateTime currentTs, long windowMins) {
        long count = 0;
        for (JsonNode past : session.getEventHistory()) {
            if ("LOGIN".equals(past.get("type").asText())
                    && deviceId.equals(textOrNull(past, "device_id"))
                    && inWindow(past, currentTs, windowMins)
                    && past.hasNonNull("success")
                    && !past.get("success").asBoolean()) {
                count++;
            }
        }
        return count;
    }

    private long countDeviceDistinctCustomers(SessionState session, String deviceId, OffsetDateTime currentTs, long windowMins) {
        Set<Object> customers = new HashSet<>();
        for (JsonNode past : session.getEventHistory()) {
            String t = past.get("type").asText();
            if (("LOGIN".equals(t) || "TRANSFER".equals(t))
                    && deviceId.equals(textOrNull(past, "device_id"))
                    && inWindow(past, currentTs, windowMins)
                    && past.hasNonNull("customer")) {
                Object cust = typedValue(past.get("customer").get("id"));
                if (cust != null) customers.add(cust);
            }
        }
        return customers.size();
    }

    private long countCustomerDistinctDevices(SessionState session, String customerId, OffsetDateTime currentTs, long windowMins) {
        Set<Object> devices = new HashSet<>();
        for (JsonNode past : session.getEventHistory()) {
            if ("LOGIN".equals(past.get("type").asText())
                    && customerId.equals(customerIdOf(past))
                    && inWindow(past, currentTs, windowMins)) {
                Object dev = typedValue(past.get("device_id"));
                if (dev != null) devices.add(dev);
            }
        }
        return devices.size();
    }

    private String latestAccountTextField(SessionState session, String accountId, Set<String> types, String fieldName) {
        List<JsonNode> history = session.getEventHistory();
        for (int i = history.size() - 1; i >= 0; i--) {
            JsonNode past = history.get(i);
            if (types.contains(past.get("type").asText()) && accountId.equals(textOrNull(past, "account_id"))) {
                return textOrNull(past, fieldName);
            }
        }
        return null;
    }

    private String latestCustomerTextField(SessionState session, String customerId, String eventType, String fieldName) {
        List<JsonNode> history = session.getEventHistory();
        for (int i = history.size() - 1; i >= 0; i--) {
            JsonNode past = history.get(i);
            if (eventType.equals(past.get("type").asText()) && customerId.equals(customerIdOf(past))) {
                return textOrNull(past, fieldName);
            }
        }
        return null;
    }

    private Long minsSinceCustomerEvent(SessionState session, String customerId, String eventType, Boolean loginSuccessFilter, OffsetDateTime currentTs) {
        List<JsonNode> history = session.getEventHistory();
        for (int i = history.size() - 1; i >= 0; i--) {
            JsonNode past = history.get(i);
            if (eventType.equals(past.get("type").asText()) && customerId.equals(customerIdOf(past))) {
                if (loginSuccessFilter != null) {
                    if (!past.hasNonNull("success") || past.get("success").asBoolean() != loginSuccessFilter) {
                        continue;
                    }
                }
                OffsetDateTime pastTs = OffsetDateTime.parse(past.get("ts").asText());
                long secs = Duration.between(pastTs, currentTs).getSeconds();
                return secs >= 0 ? secs / 60L : null;
            }
        }
        return null;
    }

    private Long minsSinceAccountOut(SessionState session, String accountId, OffsetDateTime currentTs) {
        List<JsonNode> history = session.getEventHistory();
        for (int i = history.size() - 1; i >= 0; i--) {
            JsonNode past = history.get(i);
            if (OUTGOING_TYPES.contains(past.get("type").asText()) && accountId.equals(textOrNull(past, "account_id"))) {
                OffsetDateTime pastTs = OffsetDateTime.parse(past.get("ts").asText());
                long secs = Duration.between(pastTs, currentTs).getSeconds();
                return secs >= 0 ? secs / 60L : null;
            }
        }
        return null;
    }

    private Long minsSinceBeneficiaryAdd(SessionState session, String customerId, String cpAccountId, OffsetDateTime currentTs) {
        List<JsonNode> history = session.getEventHistory();
        for (int i = history.size() - 1; i >= 0; i--) {
            JsonNode past = history.get(i);
            if ("BENEFICIARY_ADD".equals(past.get("type").asText())
                    && customerId.equals(customerIdOf(past))
                    && past.hasNonNull("beneficiary")
                    && cpAccountId.equals(textOrNull(past.get("beneficiary"), "account_id"))) {
                OffsetDateTime pastTs = OffsetDateTime.parse(past.get("ts").asText());
                long secs = Duration.between(pastTs, currentTs).getSeconds();
                return secs >= 0 ? secs / 60L : null;
            }
        }
        return null;
    }

    private long sumNewPayeeTransfers(SessionState session, String accountId, OffsetDateTime currentTs, long windowMins) {
        long sum = 0;
        for (JsonNode past : session.getEventHistory()) {
            if ("TRANSFER".equals(past.get("type").asText())
                    && accountId.equals(textOrNull(past, "account_id"))
                    && inWindow(past, currentTs, windowMins)
                    && past.hasNonNull("amount")
                    && past.hasNonNull("counterparty")) {
                JsonNode cp = past.get("counterparty");
                if (!cp.has("first_seen") || cp.get("first_seen").isNull()) {
                    sum += past.get("amount").asLong();
                }
            }
        }
        return sum;
    }

    private long sumAccountOut(SessionState session, JsonNode currentEvent, String accountId, OffsetDateTime currentTs, long windowMins, boolean includeCurrent) {
        long sum = 0;
        for (JsonNode past : session.getEventHistory()) {
            if (OUTGOING_TYPES.contains(past.get("type").asText())
                    && accountId.equals(textOrNull(past, "account_id"))
                    && inWindow(past, currentTs, windowMins)
                    && past.hasNonNull("amount")) {
                sum += past.get("amount").asLong();
            }
        }
        if (includeCurrent && OUTGOING_TYPES.contains(currentEvent.get("type").asText()) && currentEvent.hasNonNull("amount")) {
            sum += currentEvent.get("amount").asLong();
        }
        return sum;
    }

    private String textOrNull(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field) || !node.get(field).isTextual()) {
            return null;
        }
        return node.get(field).asText();
    }

    private String customerIdOf(JsonNode event) {
        if (!event.hasNonNull("customer") || !event.get("customer").isObject()) {
            return null;
        }
        return textOrNull(event.get("customer"), "id");
    }

    private String counterpartyAccountOf(JsonNode event) {
        if (!event.hasNonNull("counterparty") || !event.get("counterparty").isObject()) {
            return null;
        }
        return textOrNull(event.get("counterparty"), "account_id");
    }

    private Object typedValue(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isTextual()) return node.asText();
        if (node.isIntegralNumber()) return node.asLong();
        if (node.isBoolean()) return node.asBoolean();
        return node.toString();
    }
}
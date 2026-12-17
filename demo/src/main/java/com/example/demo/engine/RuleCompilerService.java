package com.example.demo.engine;

import com.example.demo.exception.ErrorCode;
import com.example.demo.exception.NightWatchException;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class RuleCompilerService {

    private static final Set<String> VALID_DECISIONS = Set.of("APPROVE", "HOLD", "DECLINE");
    private static final Set<String> VALID_REASONS = Set.of(
            "ACCOUNT_TAKEOVER",
            "MULE_ACTIVITY",
            "SOCIAL_ENGINEERING_SCAM",
            "CARD_TESTING",
            "DORMANT_REACTIVATION",
            "NONE"
    );

    private static final Pattern NUMBER_PATTERN = Pattern.compile("(-?\\d+)");
    private static final Pattern QUOTED_STRING_PATTERN = Pattern.compile("\"([^\"]*)\"");

    private final FeatureExtractorService featureExtractor;

    public RuleCompilerService(FeatureExtractorService featureExtractor) {
        this.featureExtractor = featureExtractor;
    }

    public CompiledRuleset compile(JsonNode rulesetNode) {
        if (rulesetNode == null || !rulesetNode.isObject()) {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }
        if (!rulesetNode.hasNonNull("version")
                || !rulesetNode.hasNonNull("default")
                || !rulesetNode.has("rules")
                || !rulesetNode.get("rules").isArray()) {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }

        String version = rulesetNode.get("version").asText();
        JsonNode defaultNode = rulesetNode.get("default");
        if (!defaultNode.isObject()
                || !defaultNode.hasNonNull("decision")
                || !defaultNode.hasNonNull("reason")) {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }

        String defaultDecision = defaultNode.get("decision").asText().trim().toUpperCase(Locale.ROOT);
        String defaultReason = defaultNode.get("reason").asText().trim().toUpperCase(Locale.ROOT);
        if (!VALID_DECISIONS.contains(defaultDecision) || !VALID_REASONS.contains(defaultReason)) {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }

        List<CompiledRule> compiledRules = new ArrayList<>();
        for (JsonNode ruleNode : rulesetNode.get("rules")) {
            compiledRules.add(compileSingleRule(ruleNode));
        }

        compiledRules.sort(
                Comparator.comparingInt(CompiledRule::priority)
                        .thenComparing(CompiledRule::id)
        );

        return new CompiledRuleset(version, defaultDecision, defaultReason, List.copyOf(compiledRules));
    }

    private CompiledRule compileSingleRule(JsonNode ruleNode) {
        if (!ruleNode.isObject()
                || !ruleNode.hasNonNull("id")
                || !ruleNode.hasNonNull("priority") || !ruleNode.get("priority").isInt()
                || !ruleNode.hasNonNull("enabled") || !ruleNode.get("enabled").isBoolean()
                || !ruleNode.hasNonNull("text") || !ruleNode.get("text").isTextual()) {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }

        String id = ruleNode.get("id").asText();
        int priority = ruleNode.get("priority").asInt();
        boolean enabled = ruleNode.get("enabled").asBoolean();
        String text = ruleNode.get("text").asText().trim();

        if (text.isEmpty()) {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }

        try {
            return parseRuleText(id, priority, enabled, text);
        } catch (NightWatchException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }
    }

    private CompiledRule parseRuleText(String id, int priority, boolean enabled, String text) {
        String lower = text.toLowerCase(Locale.ROOT);

        String outcome;
        if (indexOfWordPhrase(lower, "decline it") >= 0) {
            outcome = "DECLINE";
        } else if (indexOfWordPhrase(lower, "hold it") >= 0) {
            outcome = "HOLD";
        } else if (indexOfWordPhrase(lower, "approve it") >= 0) {
            outcome = "APPROVE";
        } else {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }

        String reasonCode;
        if (lower.contains("account takeover")) {
            reasonCode = "ACCOUNT_TAKEOVER";
        } else if (lower.contains("mule activity")) {
            reasonCode = "MULE_ACTIVITY";
        } else if (lower.contains("social engineering scam")) {
            reasonCode = "SOCIAL_ENGINEERING_SCAM";
        } else if (lower.contains("card testing")) {
            reasonCode = "CARD_TESTING";
        } else if (lower.contains("dormant reactivation")) {
            reasonCode = "DORMANT_REACTIVATION";
        } else if (lower.contains("no fraud reason")) {
            reasonCode = "NONE";
        } else {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }

        boolean freeze = "DECLINE".equals(outcome) && lower.contains("freeze the account");

        boolean stop;
        if (lower.contains("don't check any further rules") || lower.contains("do not check any further rules")) {
            stop = true;
        } else if (lower.contains("keep checking the rest")) {
            stop = false;
        } else {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }

        String conditionClause = extractConditionClause(text);
        Set<String> referencedFacts = new LinkedHashSet<>();
        RuleCondition condition = parseGroupOrLeaf(conditionClause, referencedFacts);

        return new CompiledRule(
                id,
                priority,
                enabled,
                outcome,
                reasonCode,
                freeze,
                stop,
                Set.copyOf(referencedFacts),
                condition,
                text
        );
    }

    private String extractConditionClause(String text) {
        String trimmed = text.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        if (lower.startsWith("if ") || lower.startsWith("when ")) {
            int start = lower.startsWith("if ") ? 3 : 5;
            int end = findEarliestOutcomeBoundary(lower, start);
            if (end <= start) {
                throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
            }
            return trimmed.substring(start, end).trim();
        }

        int whenIdx = lower.indexOf(" when ");
        int ifIdx = lower.indexOf(" if ");
        int condStart = -1;
        if (whenIdx >= 0 && ifIdx >= 0) {
            condStart = Math.min(whenIdx + 6, ifIdx + 4);
        } else if (whenIdx >= 0) {
            condStart = whenIdx + 6;
        } else if (ifIdx >= 0) {
            condStart = ifIdx + 4;
        }

        if (condStart < 0) {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }

        int condEnd = trimmed.length();
        String[] stopSentinels = {
                ". once that matches",
                ". if it matches",
                ". if that matches",
                ", and don't check",
                ", and do not check",
                ", and keep checking"
        };
        for (String sentinel : stopSentinels) {
            int idx = lower.indexOf(sentinel, condStart);
            if (idx >= 0 && idx < condEnd) {
                condEnd = idx;
            }
        }
        String extracted = trimmed.substring(condStart, condEnd).trim();
        if (extracted.endsWith(".")) {
            extracted = extracted.substring(0, extracted.length() - 1).trim();
        }
        return extracted;
    }

    private int findEarliestOutcomeBoundary(String lower, int fromIndex) {
        String[] markers = {
                ", then ",
                " then ",
                ", approve it",
                ", hold it",
                ", decline it"
        };
        int earliest = -1;
        for (String m : markers) {
            int idx = lower.indexOf(m, fromIndex);
            if (idx >= 0 && (earliest < 0 || idx < earliest)) {
                earliest = idx;
            }
        }
        return earliest;
    }

    private RuleCondition parseGroupOrLeaf(String rawClause, Set<String> referencedFacts) {
        String clause = stripOuterParenthesesOrPunctuation(rawClause);
        String lower = clause.toLowerCase(Locale.ROOT);

        if (lower.contains("all of an empty list of conditions")) {
            return (s, e, c) -> true;
        }
        if (lower.contains("any of an empty list of conditions") || lower.contains("one of an empty list of conditions")) {
            return (s, e, c) -> false;
        }

        if (lower.startsWith("it is not the case that ")) {
            String inner = clause.substring("it is not the case that ".length()).trim();
            RuleCondition innerCond = parseGroupOrLeaf(inner, referencedFacts);
            return (s, e, c) -> !innerCond.test(s, e, c);
        }

        int colonIdx = findTopLevelColonAfterGroupHeader(lower);
        if (colonIdx > 0) {
            String header = lower.substring(0, colonIdx).trim();
            String body = clause.substring(colonIdx + 1).trim();
            boolean isAny = header.contains("any") || header.contains("one of these") || header.contains("either");
            List<String> items = splitTopLevelListItems(body);
            List<RuleCondition> children = new ArrayList<>();
            for (String item : items) {
                children.add(parseGroupOrLeaf(item, referencedFacts));
            }
            return isAny ? anyOf(children) : allOf(children);
        }

        if (lower.startsWith("both ") && countTopLevelConjunctions(lower) == 1) {
            String withoutBoth = clause.substring(5).trim();
            List<String> parts = splitTopLevelByKeyword(withoutBoth, "and");
            if (parts.size() >= 2) {
                List<RuleCondition> children = new ArrayList<>();
                for (String p : parts) {
                    children.add(parseGroupOrLeaf(p, referencedFacts));
                }
                return allOf(children);
            }
        }

        if (lower.startsWith("either ") && !hasTopLevelAndOutsideEither(lower)) {
            String withoutEither = clause.substring(7).trim();
            List<String> parts = splitTopLevelByKeyword(withoutEither, "or");
            if (parts.size() >= 2) {
                List<RuleCondition> children = new ArrayList<>();
                for (String p : parts) {
                    children.add(parseGroupOrLeaf(p, referencedFacts));
                }
                return anyOf(children);
            }
        }

        List<String> topAndParts = splitTopLevelByKeyword(clause, "and");
        if (topAndParts.size() > 1) {
            List<RuleCondition> children = new ArrayList<>();
            for (String part : topAndParts) {
                String cleaned = part.replaceFirst("(?i)^on top of (both of those|that|all of those)\\s+", "").trim();
                children.add(parseGroupOrLeaf(cleaned, referencedFacts));
            }
            return allOf(children);
        }

        List<String> topOrParts = splitTopLevelByKeyword(clause, "or");
        if (topOrParts.size() > 1) {
            List<RuleCondition> children = new ArrayList<>();
            for (String part : topOrParts) {
                children.add(parseGroupOrLeaf(part, referencedFacts));
            }
            return anyOf(children);
        }

        return parseLeafCondition(clause, referencedFacts);
    }

    private RuleCondition parseLeafCondition(String leafRaw, Set<String> referencedFacts) {
        String leaf = stripOuterParenthesesOrPunctuation(leafRaw);
        String lower = leaf.toLowerCase(Locale.ROOT);

        String factKey = identifyFactKeyword(lower);
        if (factKey != null && !factKey.startsWith("unknown.")) {
            referencedFacts.add(factKey);
        }

        if ("counterparty.is_new".equals(factKey)) {
            if (lower.contains("is missing or null")) {
                return (s, e, c) -> featureExtractor.resolveFactOrField(s, e, c, factKey) == null;
            }
            if (lower.contains("equals the number") || lower.contains("equals the string")) {
                Object typedTarget = parseTypedLiteral(leaf);
                return (s, e, c) -> strictEquals(featureExtractor.resolveFactOrField(s, e, c, factKey), typedTarget);
            }
            boolean expected = !(lower.contains("not new") || lower.contains("has paid before") || lower.contains("have paid before") || lower.contains("is false") || lower.contains("equals false"));
            return (s, e, c) -> Boolean.valueOf(expected).equals(featureExtractor.resolveFactOrField(s, e, c, factKey));
        }

        if ("counterparty.confirmed_fraud".equals(factKey)) {
            if (lower.contains("is missing or null")) {
                return (s, e, c) -> featureExtractor.resolveFactOrField(s, e, c, factKey) == null;
            }
            boolean expected = !(lower.contains("not confirmed") || lower.contains("is false") || lower.contains("equals false"));
            return (s, e, c) -> Boolean.valueOf(expected).equals(featureExtractor.resolveFactOrField(s, e, c, factKey));
        }

        if ("txn.geo_is_home".equals(factKey)) {
            if (lower.contains("is missing or null")) {
                return (s, e, c) -> featureExtractor.resolveFactOrField(s, e, c, factKey) == null;
            }
            boolean expected = !(lower.contains("outside") || lower.contains("not in") || lower.contains("other than") || lower.contains("is false") || lower.contains("equals false"));
            return (s, e, c) -> Boolean.valueOf(expected).equals(featureExtractor.resolveFactOrField(s, e, c, factKey));
        }

        if ("event.success".equals(factKey)) {
            boolean expected = !(lower.contains("failed") || lower.contains("unsuccessful") || lower.contains("is false") || lower.contains("equals false"));
            return (s, e, c) -> Boolean.valueOf(expected).equals(featureExtractor.resolveFactOrField(s, e, c, factKey));
        }

        if ("event.type".equals(factKey) && !hasExplicitOperator(lower)) {
            String targetType = detectEventTypeLiteral(lower);
            if (targetType != null) {
                return (s, e, c) -> targetType.equals(featureExtractor.resolveFactOrField(s, e, c, "event.type"));
            }
        }

        if ("event.rail".equals(factKey) && !hasExplicitOperator(lower)) {
            String rail = detectRailLiteral(leaf);
            if (rail != null) {
                return (s, e, c) -> rail.equals(featureExtractor.resolveFactOrField(s, e, c, "event.rail"));
            }
        }

        if ("event.entry_mode".equals(factKey) && !hasExplicitOperator(lower)) {
            String mode = lower.contains("point of sale") || leaf.contains("POS") ? "POS" : "ONLINE";
            return (s, e, c) -> mode.equals(featureExtractor.resolveFactOrField(s, e, c, "event.entry_mode"));
        }

        if ("event.customer.segment".equals(factKey) && !hasExplicitOperator(lower)) {
            String seg = detectSegmentLiteral(lower);
            if (seg != null) {
                return (s, e, c) -> seg.equals(featureExtractor.resolveFactOrField(s, e, c, "event.customer.segment"));
            }
        }

        if ("event.customer.age_band".equals(factKey) && !hasExplicitOperator(lower)) {
            String band = detectAgeBandLiteral(lower);
            if (band != null) {
                return (s, e, c) -> band.equals(featureExtractor.resolveFactOrField(s, e, c, "event.customer.age_band"));
            }
        }

        final String targetKey = (factKey != null) ? factKey : "unknown.fact";

        if (lower.contains("is missing or null") || lower.endsWith("is missing") || lower.endsWith("is null")) {
            return (s, e, c) -> featureExtractor.resolveFactOrField(s, e, c, targetKey) == null;
        }

        if (lower.contains("contains any of")) {
            List<String> needles = extractQuotedStrings(leaf);
            List<String> normalizedNeedles = needles.stream()
                    .map(n -> Normalizer.normalize(n, Normalizer.Form.NFC).toLowerCase(Locale.ROOT))
                    .toList();
            return (s, e, c) -> {
                Object val = featureExtractor.resolveFactOrField(s, e, c, targetKey);
                if (!(val instanceof String str) || normalizedNeedles.isEmpty()) {
                    return false;
                }
                String normVal = Normalizer.normalize(str, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
                for (String needle : normalizedNeedles) {
                    if (normVal.contains(needle)) {
                        return true;
                    }
                }
                return false;
            };
        }

        if (lower.contains("is one of") || lower.contains("is none of") || lower.contains("is not one of")) {
            boolean negated = lower.contains("is none of") || lower.contains("is not one of");
            if (lower.contains("empty list")) {
                return (s, e, c) -> {
                    Object val = featureExtractor.resolveFactOrField(s, e, c, targetKey);
                    if (val == null) return false;
                    return negated;
                };
            }
            List<Object> listValues = extractListLiterals(leaf);
            return (s, e, c) -> {
                Object val = featureExtractor.resolveFactOrField(s, e, c, targetKey);
                if (val == null) return false;
                boolean found = false;
                for (Object item : listValues) {
                    if (strictEquals(val, item)) {
                        found = true;
                        break;
                    }
                }
                return negated != found;
            };
        }

        if (lower.contains("is not equal to") || lower.contains("is something other than")) {
            Object targetVal = extractComparisonTargetValue(leaf, lower);
            return (s, e, c) -> {
                Object actual = featureExtractor.resolveFactOrField(s, e, c, targetKey);
                if (actual == null || targetVal == null) return false;
                if (!sameJsonCategory(actual, targetVal)) return false;
                return !strictEquals(actual, targetVal);
            };
        }

        String numOp = detectNumericOperator(lower);
        if (numOp != null) {
            long threshold = extractComparisonNumber(lower, targetKey);
            return (s, e, c) -> {
                Object actual = featureExtractor.resolveFactOrField(s, e, c, targetKey);
                if (!(actual instanceof Long actualLong)) {
                    return false;
                }
                return switch (numOp) {
                    case "gte" -> actualLong >= threshold;
                    case "lte" -> actualLong <= threshold;
                    case "gt" -> actualLong > threshold;
                    case "lt" -> actualLong < threshold;
                    default -> false;
                };
            };
        }

        Object targetVal = extractComparisonTargetValue(leaf, lower);
        return (s, e, c) -> {
            Object actual = featureExtractor.resolveFactOrField(s, e, c, targetKey);
            return strictEquals(actual, targetVal);
        };
    }

    private String identifyFactKeyword(String lower) {
        if (lower.contains("sim swap") || (lower.contains("sim") && (lower.contains("swapped") || lower.contains("replaced")))) {
            return "f.mins_since_sim_swap";
        }
        if (lower.contains("device change")
                || (lower.contains("device") && (lower.contains("changed") || lower.contains("moved")))) {
            return (lower.contains("new device") && !lower.contains("minutes")) ? "f.new_device" : "f.mins_since_device_change";
        }
        if (lower.contains("password") && lower.contains("reset")) {
            return (lower.contains("method") || lower.contains("how the password")) ? "f.last_reset_method" : "f.mins_since_reset";
        }
        if (lower.contains("beneficiary") || (lower.contains("saved") && lower.contains("payee"))) {
            if (lower.contains("minutes") || lower.contains("since")) return "counterparty.mins_since_beneficiary_add";
            if (lower.contains("bank")) return "event.beneficiary.bank";
            if (lower.contains("name")) return "event.beneficiary.name";
            return "event.beneficiary.account_id";
        }
        if (lower.contains("fail") && (lower.contains("log in") || lower.contains("login"))) {
            if (lower.contains("same device") && lower.contains("30 minutes")) return "f.dev_fail_30m";
            if (lower.contains("20 minutes")) return "f.failed_logins_20m";
            if (lower.contains("25 minutes")) return "f.failed_25m";
            if (lower.contains("30 minutes")) return "f.failed_logins_30m";
            if (lower.contains("45 minutes")) return "f.failed_logins_45m";
            if (lower.contains("60 minutes")) return "f.failed_logins_60m";
            return "f.mins_since_fail";
        }
        if (lower.contains("different") && lower.contains("device") && lower.contains("60 minutes")) return "f.devices_60m";
        if (lower.contains("different") && lower.contains("customer") && lower.contains("same device") && lower.contains("60 minutes")) return "f.dev_people_60m";
        if (lower.contains("same device") && lower.contains("10000") && lower.contains("60 minutes")) return "f.dev_big_60m";
        if ((lower.contains("successful login") || lower.contains("logged in")) && (lower.contains("minutes") || lower.contains("since"))) {
            return "f.mins_since_login";
        }

        if ((lower.contains("sum") || lower.contains("total")) && lower.contains("90 minutes") && (lower.contains("never paid") || lower.contains("new payee"))) {
            return "f.out_new_sum_90m";
        }

        if (lower.contains("outgoing payment")) {
            boolean isSum = lower.contains("sum") || lower.contains("total amount") || lower.contains("total value");
            if (isSum) {
                if (lower.contains("30 minutes") && (lower.contains("including") || lower.contains("also counts"))) return "f.out_sum_30m_inc";
                if (lower.contains("15 minutes")) return "f.out_sum_15m";
                if (lower.contains("30 minutes")) return "f.out_sum_30m";
                if (lower.contains("60 minutes")) return "f.out_sum_60m";
                if (lower.contains("90 minutes")) return "f.out_sum_90m";
            }
            if (lower.contains("10 minutes")) return "f.out_count_10m";
            if (lower.contains("15 minutes")) return "f.out_count_15m";
            if (lower.contains("20 minutes")) return "f.out_count_20m";
            if (lower.contains("25 minutes")) return "f.out_count_25m";
            if (lower.contains("30 minutes")) return "f.out_count_30m";
            if (lower.contains("60 minutes")) return "f.out_cnt_60m";
            return "f.mins_since_out";
        }

        if (lower.contains("card payment")) {
            if (lower.contains("largest")) {
                if (lower.contains("120 minutes")) return "f.card_max_120m";
                if (lower.contains("30 minutes")) return "f.card_max_30m";
            }
            if (lower.contains("100") && lower.contains("10 minutes")) return "f.small_card_10m";
            if (lower.contains("5 minutes")) return "f.card_cnt_5m";
            if (lower.contains("10 minutes")) return "f.card_count_10m";
            if (lower.contains("15 minutes")) return "f.card_txn_15m";
            if (lower.contains("30 minutes")) return "f.card_30m";
        }

        if (lower.contains("mfs cash-out") || lower.contains("cash-out")) {
            if (lower.contains("different") && lower.contains("agent") && lower.contains("90 minutes")) return "f.agents_90m";
            if (lower.contains("largest") && lower.contains("45 minutes")) return "f.cash_max_45m";
            if (lower.contains("same customer") && lower.contains("60 minutes")) return "f.cash_count_60m";
            if (lower.contains("10 minutes")) return "f.cashouts_10m";
        }

        if (lower.contains("bill payment") && lower.contains("20 minutes")) return "f.bills_20m";

        if (lower.contains("same payee")) {
            if (lower.contains("30 minutes")) return "f.cp_senders_30m";
            if (lower.contains("15 minutes")) return "f.senders_15m";
            if (lower.contains("60 minutes")) {
                return (lower.contains("does not count") || lower.contains("payer")) ? "f.payers_60m" : "f.senders_to_cp_60m";
            }
        }
        if (lower.contains("largest") && lower.contains("transfer") && lower.contains("60 minutes")) return "f.tr_max_60m";
        if ((lower.contains("sum") || lower.contains("total")) && lower.contains("transfers or logins") && lower.contains("60 minutes")) return "f.cust_amt_60m";

        if (lower.contains("latest earlier") && lower.contains("memo")) {
            return lower.contains("mfs cash-out") ? "f.last_out_memo" : "f.last_memo";
        }
        if (lower.contains("memo")) return "event.memo";

        if (lower.contains("confirmed") && lower.contains("fraud")) return "counterparty.confirmed_fraud";
        if (lower.contains("first paid this payee") && lower.contains("days")) return "counterparty.first_seen_days";
        if (lower.contains("never paid before") || lower.contains("payee is new") || lower.contains("new payee")) return "counterparty.is_new";
        if (lower.contains("payee's account")) return "event.counterparty.account_id";
        if (lower.contains("payee's bank")) return "event.counterparty.bank";
        if (lower.contains("payee's name")) return "event.counterparty.name";

        if (lower.contains("available balance") || lower.contains("could still spend")) return "account.balance";
        if (lower.contains("hour") && lower.contains("dhaka")) return "txn.hour";
        if (lower.contains("home city") || lower.contains("home district") || lower.contains("usual city") || lower.contains("home location")) return "txn.geo_is_home";
        if (lower.contains("monthly") && (lower.contains("percent") || lower.contains("%") || lower.contains("pct"))) return "txn.amount_pct_of_monthly_avg";

        if (lower.contains("the amount") || lower.startsWith("amount ") || lower.contains(" amount ")) return "event.amount";
        if (lower.contains("rail") || lower.contains("sent by rtgs") || lower.contains("sent by npsb") || lower.contains("sent by beftn")) return "event.rail";
        if (lower.contains("entry mode") || lower.contains("point of sale") || lower.contains("card was used")) return "event.entry_mode";
        if (lower.contains("merchant's category") || lower.contains("what the merchant sells")) return "event.merchant.category";
        if (lower.contains("merchant's country")) return "event.merchant.country";
        if (lower.contains("merchant")) return "event.merchant.id";
        if (lower.contains("biller category") || lower.contains("kind of bill")) return "event.biller_category";
        if (lower.contains("source country") || lower.contains("remittance came from")) return "event.source_country";
        if (lower.contains("salary") && lower.contains("paid")) return "event.source";
        if (lower.contains("segment") || lower.contains("elderly") || lower.contains("salaried") || lower.contains("student") || lower.contains("expat")) return "event.customer.segment";
        if (lower.contains("age band") || lower.contains("aged ")) return "event.customer.age_band";
        if (lower.contains("account was opened") || lower.contains("account age")) return "event.customer.account_age_days";
        if (lower.contains("last active")) return "event.customer.last_active_days";
        if (lower.contains("average monthly outgoing")) return "event.customer.avg_monthly_out";
        if (lower.contains("event type") || detectEventTypeLiteral(lower) != null) return "event.type";
        if (lower.contains("login")) return "event.success";

        return "unknown." + lower.replaceAll("[^a-z0-9]+", "_");
    }

    private boolean hasExplicitOperator(String lower) {
        return lower.contains("is one of")
                || lower.contains("is none of")
                || lower.contains("is not equal to")
                || lower.contains("is something other than")
                || lower.contains("is equal to")
                || lower.contains("equals ")
                || lower.contains("is missing");
    }

    private String detectEventTypeLiteral(String lower) {
        if (lower.contains("mfs cash-out")) return "MFS_CASHOUT";
        if (lower.contains("card payment")) return "CARD_TXN";
        if (lower.contains("bill payment")) return "BILL_PAY";
        if (lower.contains("salary credit")) return "SALARY_CREDIT";
        if (lower.contains("incoming remittance")) return "REMITTANCE_IN";
        if (lower.contains("a transfer") || lower.contains("is transfer")) return "TRANSFER";
        return null;
    }

    private String detectRailLiteral(String text) {
        if (text.contains("RTGS")) return "RTGS";
        if (text.contains("NPSB")) return "NPSB";
        if (text.contains("BEFTN")) return "BEFTN";
        if (text.contains("INTERNAL")) return "INTERNAL";
        return null;
    }

    private String detectSegmentLiteral(String lower) {
        if (lower.contains("elderly")) return "ELDERLY";
        if (lower.contains("salaried")) return "SALARIED";
        if (lower.contains("student")) return "STUDENT";
        if (lower.contains("business")) return "BUSINESS";
        if (lower.contains("expat")) return "EXPAT_FAMILY";
        if (lower.contains("general")) return "GENERAL";
        return null;
    }

    private String detectAgeBandLiteral(String lower) {
        if (lower.contains("60+") || lower.contains("60 or more")) return "60+";
        if (lower.contains("46-59") || lower.contains("46 to 59")) return "46-59";
        if (lower.contains("36-45") || lower.contains("36 to 45")) return "36-45";
        if (lower.contains("26-35") || lower.contains("26 to 35")) return "26-35";
        if (lower.contains("18-25") || lower.contains("18 to 25")) return "18-25";
        return null;
    }

    private String detectNumericOperator(String lower) {
        if (lower.contains("or more") || lower.contains("at least")) return "gte";
        if (lower.contains("or less") || lower.contains("no more than") || lower.contains("at most")) return "lte";
        if (lower.contains("more than") || lower.contains("greater than")) return "gt";
        if (lower.contains("less than") || lower.contains("fewer than")) return "lt";
        return null;
    }

    private long extractComparisonNumber(String lower, String factKey) {
        String cleaned = lower;
        if (!factKey.contains("mins_since")) {
            cleaned = lower.replaceAll("in the \\d+ minutes before( this (event|one))?", "");
        }
        Matcher m = NUMBER_PATTERN.matcher(cleaned);
        Long lastNum = null;
        while (m.find()) {
            lastNum = Long.parseLong(m.group(1));
        }
        if (lastNum == null) {
            throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
        }
        return lastNum;
    }

    private Object extractComparisonTargetValue(String leaf, String lower) {
        if (lower.contains("the number ") || lower.contains("the string ")) {
            return parseTypedLiteral(leaf);
        }
        List<String> quoted = extractQuotedStrings(leaf);
        if (!quoted.isEmpty()) {
            return quoted.get(quoted.size() - 1);
        }
        if (lower.endsWith(" true") || lower.contains(" equals true") || lower.contains(" is true")) return Boolean.TRUE;
        if (lower.endsWith(" false") || lower.contains(" equals false") || lower.contains(" is false")) return Boolean.FALSE;
        if (lower.endsWith(" null")) return null;

        String rail = detectRailLiteral(leaf);
        if (rail != null) return rail;
        String seg = detectSegmentLiteral(lower);
        if (seg != null) return seg;
        String band = detectAgeBandLiteral(lower);
        if (band != null) return band;
        String evType = detectEventTypeLiteral(lower);
        if (evType != null) return evType;

        String cleaned = lower.replaceAll("in the \\d+ minutes before( this (event|one))?", "");
        Matcher m = NUMBER_PATTERN.matcher(cleaned);
        Long lastNum = null;
        while (m.find()) {
            lastNum = Long.parseLong(m.group(1));
        }
        return lastNum;
    }

    private Object parseTypedLiteral(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("the string ")) {
            List<String> quoted = extractQuotedStrings(text);
            return quoted.isEmpty() ? "" : quoted.get(quoted.size() - 1);
        }
        if (lower.contains("the number ")) {
            int idx = lower.indexOf("the number ") + "the number ".length();
            Matcher m = NUMBER_PATTERN.matcher(text.substring(idx));
            if (m.find()) {
                return Long.parseLong(m.group(1));
            }
        }
        return null;
    }

    private List<Object> extractListLiterals(String leaf) {
        List<Object> items = new ArrayList<>();
        List<String> quoted = extractQuotedStrings(leaf);
        if (!quoted.isEmpty()) {
            items.addAll(quoted);
            return items;
        }
        int colonIdx = leaf.indexOf(':');
        String tail = colonIdx >= 0 ? leaf.substring(colonIdx + 1) : leaf;
        String[] parts = tail.split(",|\\s+or\\s+|\\s+and\\s+");
        for (String p : parts) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            if ("true".equalsIgnoreCase(t)) items.add(Boolean.TRUE);
            else if ("false".equalsIgnoreCase(t)) items.add(Boolean.FALSE);
            else if (t.matches("-?\\d+")) items.add(Long.parseLong(t));
            else items.add(t);
        }
        return items;
    }

    private List<String> extractQuotedStrings(String text) {
        List<String> result = new ArrayList<>();
        Matcher m = QUOTED_STRING_PATTERN.matcher(text);
        while (m.find()) {
            result.add(m.group(1));
        }
        return result;
    }

    private boolean strictEquals(Object actual, Object target) {
        if (actual == null || target == null) return false;
        if (actual instanceof Boolean a && target instanceof Boolean b) return a.equals(b);
        if (actual instanceof Long a && target instanceof Long b) return a.equals(b);
        if (actual instanceof String a && target instanceof String b) return a.equals(b);
        return false;
    }

    private boolean sameJsonCategory(Object a, Object b) {
        return (a instanceof Boolean && b instanceof Boolean)
                || (a instanceof Long && b instanceof Long)
                || (a instanceof String && b instanceof String);
    }

    private RuleCondition allOf(List<RuleCondition> conditions) {
        return (s, e, c) -> {
            for (RuleCondition cond : conditions) {
                if (!cond.test(s, e, c)) return false;
            }
            return true;
        };
    }

    private RuleCondition anyOf(List<RuleCondition> conditions) {
        return (s, e, c) -> {
            for (RuleCondition cond : conditions) {
                if (cond.test(s, e, c)) return true;
            }
            return false;
        };
    }

    private String stripOuterParenthesesOrPunctuation(String s) {
        String res = s.trim();
        while (res.endsWith(".") || res.endsWith(",")) {
            res = res.substring(0, res.length() - 1).trim();
        }
        while (res.startsWith("(") && res.endsWith(")")) {
            res = res.substring(1, res.length() - 1).trim();
        }
        return res;
    }

    private int indexOfWordPhrase(String haystack, String phrase) {
        int idx = haystack.indexOf(phrase);
        while (idx >= 0) {
            boolean leftOk = (idx == 0) || !Character.isLetterOrDigit(haystack.charAt(idx - 1));
            int end = idx + phrase.length();
            boolean rightOk = (end == haystack.length()) || !Character.isLetterOrDigit(haystack.charAt(end));
            if (leftOk && rightOk) return idx;
            idx = haystack.indexOf(phrase, idx + 1);
        }
        return -1;
    }

    private int findTopLevelColonAfterGroupHeader(String lower) {
        boolean inQuotes = false;
        int parenDepth = 0;
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if (ch == '"') inQuotes = !inQuotes;
            if (!inQuotes) {
                if (ch == '(') parenDepth++;
                else if (ch == ')') parenDepth = Math.max(0, parenDepth - 1);
                else if (ch == ':' && parenDepth == 0) {
                    String prefix = lower.substring(0, i);
                    if (prefix.contains("things come together")
                            || prefix.contains("all of these")
                            || prefix.contains("any of these")
                            || prefix.contains("any one of these")
                            || prefix.contains("at least one of these")) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    private List<String> splitTopLevelListItems(String body) {
        List<String> items = new ArrayList<>();
        boolean inQuotes = false;
        int parenDepth = 0;
        int start = 0;
        String lower = body.toLowerCase(Locale.ROOT);

        for (int i = 0; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (ch == '"') inQuotes = !inQuotes;
            if (!inQuotes) {
                if (ch == '(') parenDepth++;
                else if (ch == ')') parenDepth = Math.max(0, parenDepth - 1);
                else if (ch == ',' && parenDepth == 0) {
                    String piece = body.substring(start, i).trim();
                    if (!piece.isEmpty()) items.add(piece);
                    start = i + 1;
                    String rem = lower.substring(start).trim();
                    if (rem.startsWith("and ")) {
                        start = lower.indexOf("and ", start) + 4;
                    } else if (rem.startsWith("or ")) {
                        start = lower.indexOf("or ", start) + 3;
                    }
                }
            }
        }
        String last = body.substring(start).trim();
        if (!last.isEmpty()) {
            items.add(last);
        }
        return items;
    }

    private int countTopLevelConjunctions(String lower) {
        return splitTopLevelByKeyword(lower, "and").size() - 1;
    }

    private boolean hasTopLevelAndOutsideEither(String lower) {
        return splitTopLevelByKeyword(lower, "and").size() > 1;
    }

    private List<String> splitTopLevelByKeyword(String text, String keyword) {
        List<String> parts = new ArrayList<>();
        String lower = text.toLowerCase(Locale.ROOT);
        boolean inQuotes = false;
        int parenDepth = 0;
        int eitherDepth = 0;
        int bothDepth = 0;
        int start = 0;

        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '"') {
                inQuotes = !inQuotes;
                continue;
            }
            if (inQuotes) continue;

            if (ch == '(') {
                parenDepth++;
                continue;
            }
            if (ch == ')') {
                parenDepth = Math.max(0, parenDepth - 1);
                continue;
            }
            if (parenDepth > 0) continue;

            if (matchesWordAt(lower, i, "either")) {
                eitherDepth++;
            } else if (matchesWordAt(lower, i, "both")) {
                bothDepth++;
            }

            if (matchesWordAt(lower, i, keyword)) {
                if ("or".equals(keyword)) {
                    String after = lower.substring(Math.min(lower.length(), i + 2)).trim();
                    if (after.startsWith("more") || after.startsWith("less")) {
                        continue;
                    }
                    if (eitherDepth > 0) {
                        eitherDepth--;
                        continue;
                    }
                }
                if ("and".equals(keyword) && bothDepth > 0) {
                    bothDepth--;
                    continue;
                }
                String piece = text.substring(start, i).trim();
                if (!piece.isEmpty()) {
                    parts.add(piece);
                }
                start = i + keyword.length();
            }
        }

        String tail = text.substring(start).trim();
        if (!tail.isEmpty()) {
            parts.add(tail);
        }
        return parts;
    }

    private boolean matchesWordAt(String lower, int idx, String word) {
        if (!lower.startsWith(word, idx)) return false;
        boolean leftOk = (idx == 0) || !Character.isLetterOrDigit(lower.charAt(idx - 1));
        int end = idx + word.length();
        boolean rightOk = (end == lower.length()) || !Character.isLetterOrDigit(lower.charAt(end));
        return leftOk && rightOk;
    }
}
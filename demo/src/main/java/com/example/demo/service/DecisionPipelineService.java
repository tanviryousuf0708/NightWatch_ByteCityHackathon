package com.example.demo.service;

import com.example.demo.engine.CompiledRuleset;
import com.example.demo.engine.RuleCompilerService;
import com.example.demo.engine.RuleEngineService;
import com.example.demo.model.response.ActionDto;
import com.example.demo.model.response.DecisionResponse;
import com.example.demo.model.state.AccountState;
import com.example.demo.model.state.HoldRecord;
import com.example.demo.model.state.SessionState;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

@Service
public class DecisionPipelineService {

    private static final Set<String> MONEY_IN_TYPES = Set.of("SALARY_CREDIT", "REMITTANCE_IN");
    private static final Set<String> MONEY_OUT_TYPES = Set.of("TRANSFER", "CARD_TXN", "BILL_PAY", "MFS_CASHOUT");

    private final RuleCompilerService ruleCompilerService;
    private final RuleEngineService ruleEngineService;

    public DecisionPipelineService(
            RuleCompilerService ruleCompilerService,
            RuleEngineService ruleEngineService
    ) {
        this.ruleCompilerService = ruleCompilerService;
        this.ruleEngineService = ruleEngineService;
    }

    public DecisionResponse execute(SessionState session, JsonNode event) {
        String type = event.get("type").asText();

        if ("SESSION_START".equals(type)) {
            initSession(session, event.get("config"));
            return DecisionResponse.ack();
        }
        if ("RULES_UPDATE".equals(type)) {
            CompiledRuleset compiled = ruleCompilerService.compile(event.get("rules"));
            session.setActiveRuleset(compiled);
            return DecisionResponse.ack();
        }
        if ("ANALYST_VERDICT".equals(type)) {
            applyAnalystVerdict(session, event);
            return DecisionResponse.ack();
        }
        if (!MONEY_IN_TYPES.contains(type) && !MONEY_OUT_TYPES.contains(type)) {
            return DecisionResponse.ack();
        }

        String accountId = event.get("account_id").asText();
        long amount = event.get("amount").asLong();
        AccountState account = session.getAccounts().get(accountId);

        // Step 1: Money coming in (credits even frozen accounts; no rules evaluated)
        if (MONEY_IN_TYPES.contains(type)) {
            account.credit(amount);
            return DecisionResponse.moneySystemDecision(
                    "APPROVE",
                    "NONE",
                    account.getAvailableBalance(),
                    "Incoming funds credited to account."
            );
        }

        // Step 2: Frozen account check
        if (session.getFrozenAccounts().contains(accountId)) {
            return DecisionResponse.moneySystemDecision(
                    "DECLINE",
                    "ACCOUNT_FROZEN",
                    account.getAvailableBalance(),
                    "Account is frozen; outgoing transaction declined."
            );
        }

        // Step 3: Insufficient funds check
        if (account.getAvailableBalance() < amount) {
            return DecisionResponse.moneySystemDecision(
                    "DECLINE",
                    "INSUFFICIENT_FUNDS",
                    account.getAvailableBalance(),
                    "Available balance is lower than transaction amount."
            );
        }

        // Step 4: Evaluate active ruleset
        RuleEngineService.EvaluationResult eval = ruleEngineService.evaluate(session, event);
        String decision = eval.decision();
        List<String> reasonCodes = eval.reasonCodes();
        List<ActionDto> actions = List.of();
        String explanation = eval.explanation();

        // Step 5: Analyst hold capacity check (by Dhaka hour YYYY-MM-DDTHH)
        if ("HOLD".equals(decision)) {
            String hourBucket = event.get("ts").asText().substring(0, 13);
            int used = session.getHoldsUsedByHour().getOrDefault(hourBucket, 0);
            if (used >= session.getHoldCapacityPerHour()) {
                decision = "APPROVE";
                reasonCodes = List.of("HOLD_CAPACITY_EXCEEDED");
                explanation = "Rule triggered HOLD, but hourly analyst hold capacity was exceeded; approved.";
            } else {
                session.getHoldsUsedByHour().put(hourBucket, used + 1);
            }
        }

        // Step 6: Freeze action if final decision is DECLINE and a matched DECLINE rule had freeze=true
        if ("DECLINE".equals(decision) && eval.shouldFreeze()) {
            session.getFrozenAccounts().add(accountId);
            actions = List.of(new ActionDto("FREEZE", accountId));
        }

        // Step 7: Apply ledger effects
        if ("APPROVE".equals(decision)) {
            account.debit(amount);
            if ("TRANSFER".equals(type) && "INTERNAL".equals(event.get("rail").asText())) {
                String payeeAccountId = event.get("counterparty").get("account_id").asText();
                session.getAccounts().get(payeeAccountId).credit(amount);
            }
        } else if ("HOLD".equals(decision)) {
            account.reserveHold(amount);
            int seq = event.get("seq").asInt();
            String rail = "TRANSFER".equals(type) ? event.get("rail").asText() : null;
            String cpId = "TRANSFER".equals(type) ? event.get("counterparty").get("account_id").asText() : null;
            session.getHoldsBySeq().put(
                    seq,
                    new HoldRecord(seq, type, accountId, amount, rail, cpId)
            );
        }

        return new DecisionResponse(
                decision,
                reasonCodes,
                eval.matchedRuleIds(),
                actions,
                account.getAvailableBalance(),
                eval.facts(),
                explanation
        );
    }

    public void initSessionConfigWithoutRules(SessionState session, JsonNode config) {
        session.setNightStart(config.get("night_start").asText());
        session.setNightEnd(config.get("night_end").asText());
        session.setGapTimeoutMs(config.get("gap_timeout_ms").asLong());
        session.setHoldCapacityPerHour(config.get("hold_capacity_per_hour").asInt());
        for (JsonNode acc : config.get("accounts")) {
            String accountId = acc.get("account_id").asText();
            String customerId = acc.get("customer_id").asText();
            long balance = acc.get("balance").asLong();
            session.getAccounts().put(accountId, new AccountState(accountId, customerId, balance));
        }
    }

    private void initSession(SessionState session, JsonNode config) {
        initSessionConfigWithoutRules(session, config);
        CompiledRuleset compiled = ruleCompilerService.compile(config.get("rules"));
        session.setActiveRuleset(compiled);
    }

    private void applyAnalystVerdict(SessionState session, JsonNode event) {
        int refSeq = event.get("ref_seq").asInt();
        String verdict = event.get("verdict").asText();

        JsonNode referencedEvent = session.getAcceptedPayloads().get(refSeq);
        if (referencedEvent == null) {
            return;
        }

        if ("FRAUD".equals(verdict) && "TRANSFER".equals(referencedEvent.get("type").asText())) {
            String payeeId = referencedEvent.get("counterparty").get("account_id").asText();
            session.getConfirmedFraudCounterparties().add(payeeId);
        }

        HoldRecord hold = session.getHoldsBySeq().get(refSeq);
        if (hold == null || hold.getStatus() != HoldRecord.Status.OPEN) {
            return;
        }

        AccountState sender = session.getAccounts().get(hold.getSenderAccountId());
        if ("FRAUD".equals(verdict)) {
            sender.releaseHold(hold.getAmount());
            hold.setStatus(HoldRecord.Status.RESOLVED_FRAUD);
        } else if ("LEGIT".equals(verdict)) {
            sender.captureHold(hold.getAmount());
            hold.setStatus(HoldRecord.Status.RESOLVED_LEGIT);
            if ("TRANSFER".equals(hold.getEventType()) && "INTERNAL".equals(hold.getRail())) {
                AccountState receiver = session.getAccounts().get(hold.getCounterpartyAccountId());
                if (receiver != null) {
                    receiver.credit(hold.getAmount());
                }
            }
        }
    }
}

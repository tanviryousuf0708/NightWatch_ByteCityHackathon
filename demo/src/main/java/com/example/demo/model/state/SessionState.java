package com.example.demo.model.state;

import com.example.demo.engine.CompiledRuleset;
import com.example.demo.model.response.DecisionResponse;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

public class SessionState {
    private final String sessionId;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition seqAdvanced = lock.newCondition();

    private int nextExpectedSeq = 1;
    private long gapTimeoutMs = 1500L;
    private int holdCapacityPerHour = 0;
    private String nightStart;
    private String nightEnd;

    private final Map<Integer, JsonNode> acceptedPayloads = new ConcurrentHashMap<>();
    private final Map<Integer, DecisionResponse> cachedResponses = new ConcurrentHashMap<>();
    private final Set<Integer> failedCompilationSeqs = ConcurrentHashMap.newKeySet();
    private final Set<Integer> skippedSeqs = ConcurrentHashMap.newKeySet();

    private final Map<String, AccountState> accounts = new HashMap<>();
    private final Set<String> frozenAccounts = new HashSet<>();
    private final Set<String> confirmedFraudCounterparties = new HashSet<>();
    private final Map<Integer, HoldRecord> holdsBySeq = new HashMap<>();
    private final Map<String, Integer> holdsUsedByHour = new HashMap<>();
    private final List<JsonNode> eventHistory = new ArrayList<>();

    private CompiledRuleset activeRuleset = CompiledRuleset.emptyDefault();

    public SessionState(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getSessionId() {
        return sessionId;
    }

    public ReentrantLock getLock() {
        return lock;
    }

    public Condition getSeqAdvanced() {
        return seqAdvanced;
    }

    public int getNextExpectedSeq() {
        return nextExpectedSeq;
    }

    public void setNextExpectedSeq(int nextExpectedSeq) {
        this.nextExpectedSeq = nextExpectedSeq;
    }

    public long getGapTimeoutMs() {
        return gapTimeoutMs;
    }

    public void setGapTimeoutMs(long gapTimeoutMs) {
        this.gapTimeoutMs = gapTimeoutMs;
    }

    public int getHoldCapacityPerHour() {
        return holdCapacityPerHour;
    }

    public void setHoldCapacityPerHour(int holdCapacityPerHour) {
        this.holdCapacityPerHour = holdCapacityPerHour;
    }

    public String getNightStart() {
        return nightStart;
    }

    public void setNightStart(String nightStart) {
        this.nightStart = nightStart;
    }

    public String getNightEnd() {
        return nightEnd;
    }

    public void setNightEnd(String nightEnd) {
        this.nightEnd = nightEnd;
    }

    public Map<Integer, JsonNode> getAcceptedPayloads() {
        return acceptedPayloads;
    }

    public Map<Integer, DecisionResponse> getCachedResponses() {
        return cachedResponses;
    }

    public Set<Integer> getFailedCompilationSeqs() {
        return failedCompilationSeqs;
    }

    public Set<Integer> getSkippedSeqs() {
        return skippedSeqs;
    }

    public Map<String, AccountState> getAccounts() {
        return accounts;
    }

    public Set<String> getFrozenAccounts() {
        return frozenAccounts;
    }

    public Set<String> getConfirmedFraudCounterparties() {
        return confirmedFraudCounterparties;
    }

    public Map<Integer, HoldRecord> getHoldsBySeq() {
        return holdsBySeq;
    }

    public Map<String, Integer> getHoldsUsedByHour() {
        return holdsUsedByHour;
    }

    public List<JsonNode> getEventHistory() {
        return eventHistory;
    }

    public CompiledRuleset getActiveRuleset() {
        return activeRuleset;
    }

    public void setActiveRuleset(CompiledRuleset activeRuleset) {
        this.activeRuleset = activeRuleset;
    }
}

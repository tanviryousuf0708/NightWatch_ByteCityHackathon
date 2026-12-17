package com.example.demo.service;

import com.example.demo.exception.ErrorCode;
import com.example.demo.exception.NightWatchException;
import com.example.demo.model.response.DecisionResponse;
import com.example.demo.model.state.SessionState;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@Service
public class SessionManager {

    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final EventValidator validator;
    private final DecisionPipelineService pipelineService;

    public SessionManager(EventValidator validator, DecisionPipelineService pipelineService) {
        this.validator = validator;
        this.pipelineService = pipelineService;
    }

    public DecisionResponse processEvent(JsonNode rawPayload) {
        validator.validateEnvelope(rawPayload);

        String sessionId = rawPayload.get("session_id").asText();
        int seq = rawPayload.get("seq").asInt();
        String type = rawPayload.get("type").asText();

        if ("SESSION_START".equals(type) && seq == 1) {
            validator.validateEventFields(rawPayload, null);
            SessionState newSession = new SessionState(sessionId);
            SessionState existing = sessions.putIfAbsent(sessionId, newSession);
            SessionState target = (existing != null) ? existing : newSession;
            return handleWithinSession(target, seq, rawPayload);
        }

        SessionState session = sessions.get(sessionId);
        if (session == null) {
            throw new NightWatchException(ErrorCode.UNKNOWN_SESSION);
        }

        return handleWithinSession(session, seq, rawPayload);
    }

    private DecisionResponse handleWithinSession(SessionState session, int seq, JsonNode payload) {
        session.getLock().lock();
        try {
            // 1. Idempotency check
            if (session.getAcceptedPayloads().containsKey(seq)) {
                JsonNode original = session.getAcceptedPayloads().get(seq);
                if (!original.equals(payload)) {
                    throw new NightWatchException(ErrorCode.PAYLOAD_MISMATCH);
                }
                if (session.getFailedCompilationSeqs().contains(seq)) {
                    throw new NightWatchException(ErrorCode.COMPILATION_FAILED);
                }
                return session.getCachedResponses().get(seq);
            }

            // 2. Stale sequence check
            if (seq < session.getNextExpectedSeq() || session.getSkippedSeqs().contains(seq)) {
                throw new NightWatchException(ErrorCode.STALE_SEQ);
            }

            // 3. Validate fields before taking a turn (invalid 400s do not consume seq)
            validator.validateEventFields(payload, session);

            // 4. Out-of-order sequence barrier with gap_timeout_ms
            long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(session.getGapTimeoutMs());
            while (seq > session.getNextExpectedSeq()) {
                long remaining = deadlineNanos - System.nanoTime();
                if (remaining <= 0) {
                    for (int missing = session.getNextExpectedSeq(); missing < seq; missing++) {
                        session.getSkippedSeqs().add(missing);
                    }
                    session.setNextExpectedSeq(seq);
                    break;
                }
                session.getSeqAdvanced().awaitNanos(remaining);
            }

            if (seq < session.getNextExpectedSeq() || session.getSkippedSeqs().contains(seq)) {
                throw new NightWatchException(ErrorCode.STALE_SEQ);
            }

            // 5. Execute pipeline (422 COMPILATION_FAILED still consumes seq turn per Section 8.4)
            DecisionResponse response;
            try {
                response = pipelineService.execute(session, payload);
            } catch (NightWatchException ex) {
                if (ex.getErrorCode() == ErrorCode.COMPILATION_FAILED) {
                    if ("SESSION_START".equals(payload.get("type").asText())) {
                        pipelineService.initSessionConfigWithoutRules(session, payload.get("config"));
                    }
                    session.getAcceptedPayloads().put(seq, payload);
                    session.getFailedCompilationSeqs().add(seq);
                    session.setNextExpectedSeq(seq + 1);
                    session.getSeqAdvanced().signalAll();
                }
                throw ex;
            }

            // 6. Commit state, cache response, and notify waiting threads
            session.getAcceptedPayloads().put(seq, payload);
            session.getCachedResponses().put(seq, response);
            session.getEventHistory().add(payload);
            session.setNextExpectedSeq(seq + 1);
            session.getSeqAdvanced().signalAll();

            return response;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted waiting for sequence ordering", e);
        } finally {
            session.getLock().unlock();
        }
    }
}

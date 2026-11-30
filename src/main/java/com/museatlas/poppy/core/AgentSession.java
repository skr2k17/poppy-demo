package com.museatlas.poppy.core;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.security.client.UserGrant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Conversation-scoped state of Muse Atlas: lifecycle state machine, the user's delegation grant,
 * per-target negotiated capabilities, cached delegated tokens and the shared context memory that
 * lets later flows (A2A) build on facts gathered by earlier ones (MCP, web).
 */
public class AgentSession {

    private static final Logger log = LoggerFactory.getLogger(AgentSession.class);

    private final String id;
    private final String userGoal;
    private final Instant createdAt = Instant.now();
    private volatile SessionState state = SessionState.CREATED;
    private final List<Transition> transitions = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, ContextEntry> context = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, CapabilityNegotiator.Result> negotiated = new ConcurrentHashMap<>();
    private final Map<String, CachedToken> delegatedTokens = new ConcurrentHashMap<>();
    private final List<String> traceIds = Collections.synchronizedList(new ArrayList<>());
    private volatile UserGrant userGrant;

    public AgentSession(String userGoal) {
        this.id = "sess-" + UUID.randomUUID().toString().substring(0, 8);
        this.userGoal = userGoal;
        transitions.add(new Transition(null, SessionState.CREATED, "session opened", createdAt));
    }

    public synchronized void transition(SessionState next, String reason) {
        SessionState current = state;
        if (current == next) {
            return;
        }
        if (!current.canTransitionTo(next)) {
            PoppyLog.of(log, PoppyPhase.SESSION_STATE).kv("from", current).kv("to", next)
                    .error("Illegal session transition {} → {} ({})", current, next, reason);
            throw new IllegalStateException("Illegal session transition " + current + " -> " + next);
        }
        state = next;
        transitions.add(new Transition(current, next, reason, Instant.now()));
        PoppyLog.of(log, PoppyPhase.SESSION_STATE).kv("from", current).kv("to", next).kv("reason", reason)
                .info("Session state {} → {} : {}", current, next, reason);
    }

    public void remember(String key, Object value, String source) {
        context.put(key, new ContextEntry(value, source, Instant.now()));
    }

    @SuppressWarnings("unchecked")
    public <T> T recall(String key) {
        ContextEntry entry = context.get(key);
        return entry == null ? null : (T) entry.value();
    }

    public void recordNegotiation(String target, CapabilityNegotiator.Result result) {
        negotiated.put(target, result);
    }

    public void addTrace(String traceId) {
        traceIds.add(traceId);
    }

    public String id() { return id; }
    public String userGoal() { return userGoal; }
    public Instant createdAt() { return createdAt; }
    public SessionState state() { return state; }
    public UserGrant userGrant() { return userGrant; }
    public void userGrant(UserGrant grant) { this.userGrant = grant; }
    public Map<String, CachedToken> delegatedTokens() { return delegatedTokens; }
    public List<String> traceIds() { return List.copyOf(traceIds); }
    public List<Transition> transitions() { synchronized (transitions) { return List.copyOf(transitions); } }
    public Map<String, ContextEntry> context() { synchronized (context) { return new LinkedHashMap<>(context); } }
    public Map<String, CapabilityNegotiator.Result> negotiated() { return Map.copyOf(negotiated); }

    public record Transition(SessionState from, SessionState to, String reason, Instant at) {
    }

    public record ContextEntry(Object value, String source, Instant at) {
    }

    public record CachedToken(String audience, String scope, String accessToken, Instant expiresAt) {
        public boolean isValid() {
            return expiresAt.isAfter(Instant.now().plusSeconds(15));
        }
    }
}

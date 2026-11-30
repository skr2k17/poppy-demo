package com.museatlas.poppy.core;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.security.client.AgentCredentialManager;
import com.museatlas.poppy.transport.PoppyEndpoints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Muse Atlas agent core - the orchestrator.
 *
 * <p>Owns the session lifecycle and delegates every external interaction to a protocol channel via
 * the {@link MessageRouter}. It never talks HTTP itself; that keeps agent logic, protocol handling
 * and transport cleanly separated.
 */
@Service
public class MuseAtlasAgent {

    private static final Logger log = LoggerFactory.getLogger(MuseAtlasAgent.class);

    private final SessionManager sessions;
    private final AgentCredentialManager credentials;
    private final ReasoningEngine reasoning;
    private final MessageRouter router;
    private final PoppyEndpoints endpoints;

    public MuseAtlasAgent(SessionManager sessions, AgentCredentialManager credentials, ReasoningEngine reasoning,
                          MessageRouter router, PoppyEndpoints endpoints) {
        this.sessions = sessions;
        this.credentials = credentials;
        this.reasoning = reasoning;
        this.router = router;
        this.endpoints = endpoints;
    }

    public AgentSession openSession(String goal) {
        AgentSession session = sessions.open(goal);
        try (var ignored = TraceContext.begin(TraceContext.traceId(), session.id())) {
            PoppyLog.of(log, PoppyPhase.SESSION_STATE).kv("goal", goal)
                    .info("Muse Atlas session {} opened for goal: \"{}\"", session.id(), goal);
        }
        return session;
    }

    /** OIDC login + delegation grant for the user who owns this session. */
    public void authenticate(AgentSession session) {
        session.transition(SessionState.AUTHENTICATING, "starting OIDC authorization-code + PKCE flow");
        try (var ignored = TraceContext.route(MuseAtlasIdentity.SHORT_NAME, "poppy-idp", PoppyPhase.AUTH_AUTHORIZE)) {
            session.userGrant(credentials.authenticateUser(session));
        } catch (RuntimeException e) {
            session.transition(SessionState.FAILED, "authentication failed: " + e.getMessage());
            throw e;
        }
        session.transition(SessionState.AUTHENTICATED,
                "delegation grant received for " + session.userGrant().subject());
    }

    /** Decomposes the user goal into channel intents. */
    public List<AgentIntent> plan(AgentSession session) {
        session.transition(SessionState.PLANNING, "decomposing user goal into protocol intents");
        ReasoningEngine.TripRequest trip = reasoning.understand(session.userGoal());
        session.remember("trip.request", trip, "reasoning-engine");

        List<AgentIntent> plan = List.of(
                new AgentIntent("intent-1", Channel.MCP, "trip-research",
                        "Gather weather, events and a drafted itinerary from the Atlas Knowledge MCP server",
                        params("city", trip.city(), "month", trip.month(), "days", trip.days())),
                new AgentIntent("intent-2", Channel.WEB, "museum-research-and-book",
                        "Browse lisbon-museums.example, pick the best-rated museum and book timed entry",
                        params("siteBase", endpoints.museumSiteBase(), "selection", "highest-rated",
                                "visitDate", trip.visitDate().toString(), "slot", "10:00",
                                "visitors", trip.partySize())),
                new AgentIntent("intent-3", Channel.A2A, "delegate-dinner-reservation",
                        "Delegate a dinner reservation near the museum to the Orion Concierge agent",
                        params("peerBase", endpoints.orionBase(), "skill", "dining.reserve",
                                "partySize", trip.partySize())));
        plan.forEach(intent -> PoppyLog.of(log, PoppyPhase.AGENT_PLAN)
                .kv("intentId", intent.id()).kv("channel", intent.channel()).kv("action", intent.action())
                .info("Plan {} [{}] {} - {}", intent.id(), intent.channel(), intent.action(), intent.description()));
        session.transition(SessionState.EXECUTING, "plan with " + plan.size() + " intents ready");
        return plan;
    }

    public IntentOutcome dispatch(AgentSession session, AgentIntent intent) {
        return router.route(session, intent);
    }

    public void complete(AgentSession session, boolean success, String reason) {
        session.transition(success ? SessionState.COMPLETED : SessionState.FAILED, reason);
    }

    private static Map<String, Object> params(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }
}

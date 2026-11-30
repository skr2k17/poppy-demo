package com.museatlas.poppy.a2a.client;

import com.museatlas.poppy.core.AgentIntent;
import com.museatlas.poppy.core.AgentSession;
import com.museatlas.poppy.core.CapabilityNegotiator;
import com.museatlas.poppy.core.Channel;
import com.museatlas.poppy.core.ChannelHandler;
import com.museatlas.poppy.core.IntentOutcome;
import com.museatlas.poppy.core.MuseAtlasIdentity;
import com.museatlas.poppy.core.ReasoningEngine;
import com.museatlas.poppy.core.SessionState;
import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.a2a.A2AMessage;
import com.museatlas.poppy.protocol.a2a.AgentCard;
import com.museatlas.poppy.security.PoppyScopes;
import com.museatlas.poppy.security.client.AgentCredentialManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Fulfils A2A-channel intents: discovery → negotiation → handshake → delegation → result → close. */
@Component
public class A2AChannelHandler implements ChannelHandler {

    private static final Logger log = LoggerFactory.getLogger(A2AChannelHandler.class);
    private static final int MAX_POLLS = 20;
    private static final long POLL_INTERVAL_MS = 250;

    private final A2AProtocolService a2a;
    private final AgentCredentialManager credentials;
    private final CapabilityNegotiator negotiator;

    public A2AChannelHandler(A2AProtocolService a2a, AgentCredentialManager credentials,
                             CapabilityNegotiator negotiator) {
        this.a2a = a2a;
        this.credentials = credentials;
        this.negotiator = negotiator;
    }

    @Override
    public Channel channel() {
        return Channel.A2A;
    }

    @Override
    @SuppressWarnings("unchecked")
    public IntentOutcome handle(AgentSession session, AgentIntent intent) {
        List<String> steps = new ArrayList<>();
        try (var hop = TraceContext.route(MuseAtlasIdentity.SHORT_NAME, "orion-concierge", PoppyPhase.A2A_DISCOVERY)) {
            // 1. Discovery
            AgentCard card = a2a.discover(intent.param("peerBase"));
            String skill = intent.param("skill");
            if (card.skills().stream().noneMatch(s -> s.id().equals(skill))) {
                throw new IllegalStateException("peer does not offer skill " + skill);
            }
            steps.add("agent card discovered (" + card.agentId() + ")");

            // 2. Capability negotiation
            try (var p = TraceContext.phase(PoppyPhase.CAPABILITY_NEGOTIATION)) {
                negotiator.negotiate(session, card.agentId(), MuseAtlasIdentity.A2A_CAPABILITIES, card.capabilities(),
                        List.of("task.delegation", "secure-messaging.x25519-a256gcm"));
            }
            steps.add("capabilities negotiated");

            // 3. Delegated token for the peer's audience
            String token = credentials.delegatedToken(session, card.authentication().audience(), List.of(
                    PoppyScopes.A2A_HANDSHAKE, PoppyScopes.A2A_MESSAGE, PoppyScopes.A2A_DELEGATE));
            steps.add("token-exchange aud=" + card.authentication().audience());

            // 4. Handshake
            ClientChannel channel = a2a.handshake(session, card, token, MuseAtlasIdentity.A2A_CAPABILITIES);
            steps.add("handshake channel=" + channel.channelId() + " key=" + channel.keyFingerprint());

            // 5. Delegate - share only the context the skill needs (data minimisation)
            session.transition(SessionState.DELEGATING, "delegating " + skill + " to " + card.agentId());
            Map<String, Object> input = delegationInput(session, intent);
            PoppyLog.of(log, PoppyPhase.A2A_TASK_DELEGATE).kv("skill", skill).kv("sharedFields", input.keySet())
                    .info("Delegating '{}' with context fields {} (email & full preferences withheld - data minimisation)",
                            skill, input.keySet());
            A2AMessage accepted = a2a.send(channel, PoppyPhase.A2A_TASK_DELEGATE,
                    new A2AMessage(A2AMessage.Kind.TASK_DELEGATE, null, Map.of("skill", skill, "input", input)));
            if (accepted.kind() != A2AMessage.Kind.TASK_ACCEPTED) {
                throw new IllegalStateException("peer rejected task: " + accepted.body());
            }
            String taskId = accepted.taskId();
            steps.add("task " + taskId + " accepted");

            // 6. Await result
            session.transition(SessionState.AWAITING_PEER, "task " + taskId + " running at " + card.agentId());
            A2AMessage result = null;
            for (int poll = 1; poll <= MAX_POLLS && result == null; poll++) {
                sleep();
                A2AMessage status = a2a.send(channel, PoppyPhase.A2A_TASK_STATUS,
                        new A2AMessage(A2AMessage.Kind.TASK_STATUS_QUERY, taskId, Map.of("poll", poll)));
                if (status.kind() == A2AMessage.Kind.TASK_RESULT) {
                    result = status;
                } else if (status.kind() == A2AMessage.Kind.ERROR) {
                    throw new IllegalStateException("peer error: " + status.body());
                }
            }
            if (result == null) {
                throw new IllegalStateException("task " + taskId + " did not complete in time");
            }
            Map<String, Object> artifact = (Map<String, Object>) result.body().get("artifact");
            try (var p = TraceContext.phase(PoppyPhase.A2A_TASK_RESULT)) {
                session.remember("dining.reservation", artifact, card.agentId() + " task " + taskId);
                PoppyLog.of(log, PoppyPhase.A2A_TASK_RESULT).kv("taskId", taskId)
                        .kv("confirmation", artifact.get("confirmation")).kv("restaurant", artifact.get("restaurant"))
                        .info("Task {} COMPLETED: {} on {} at {} ({}), confirmation {}", taskId, artifact.get("restaurant"),
                                artifact.get("date"), artifact.get("time"), artifact.get("walkFromMuseum") + " walk",
                                artifact.get("confirmation"));
            }
            session.transition(SessionState.EXECUTING, "delegated task " + taskId + " completed");
            steps.add("result received " + artifact.get("confirmation"));

            // 7. Close
            A2AMessage closed = a2a.send(channel, PoppyPhase.A2A_CLOSE,
                    new A2AMessage(A2AMessage.Kind.CHANNEL_CLOSE, null, Map.of("reason", "task complete")));
            PoppyLog.of(log, PoppyPhase.A2A_CLOSE).kv("channelId", channel.channelId())
                    .info("Channel {} closed ({}), session keys discarded", channel.channelId(), closed.kind());
            steps.add("channel closed");

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("restaurant", artifact.get("restaurant"));
            data.put("time", artifact.get("date") + " " + artifact.get("time"));
            data.put("confirmation", artifact.get("confirmation"));
            return new IntentOutcome(intent.id(), true, "Dinner reservation delegated to Orion Concierge", steps, data);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> delegationInput(AgentSession session, AgentIntent intent) {
        Map<String, Object> museum = session.recall("museum.selected");
        Map<String, Object> ticket = session.recall("museum.ticket");
        Map<String, Object> prefs = session.recall("traveler.preferences");
        Map<String, Object> dining = prefs == null ? Map.of() : (Map<String, Object>) prefs.getOrDefault("dining", Map.of());
        ReasoningEngine.TripRequest trip = session.recall("trip.request");
        // Dinner on the evening of the museum visit (from the web booking), else the planned visit date.
        String date = ticket != null
                ? LocalDateTime.parse(String.valueOf(ticket.get("startTime"))).toLocalDate().toString()
                : trip.visitDate().toString();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("date", date);
        input.put("time", "19:30");
        input.put("partySize", Integer.parseInt(intent.param("partySize")));
        input.put("district", museum == null ? "Baixa" : museum.get("district"));
        input.put("nearVenue", museum == null ? null : museum.get("name"));
        input.put("dietary", dining.get("dietary"));
        input.put("ambience", dining.get("ambience"));
        input.put("budgetPerPersonEur", dining.get("budgetPerPersonEur"));
        input.put("guestName", session.userGrant().name());
        return input;
    }

    private static void sleep() {
        try {
            Thread.sleep(POLL_INTERVAL_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while awaiting peer", e);
        }
    }
}

package com.museatlas.poppy.a2a.peer;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.AgentRef;
import com.museatlas.poppy.protocol.MessageType;
import com.museatlas.poppy.protocol.PoppyEnvelope;
import com.museatlas.poppy.protocol.PoppyHeaders;
import com.museatlas.poppy.protocol.a2a.A2AMessage;
import com.museatlas.poppy.protocol.a2a.AgentCard;
import com.museatlas.poppy.protocol.a2a.HandshakeRequest;
import com.museatlas.poppy.protocol.a2a.HandshakeResponse;
import com.museatlas.poppy.protocol.a2a.TaskState;
import com.museatlas.poppy.security.AudienceGuard;
import com.museatlas.poppy.security.PoppyAuthProperties;
import com.museatlas.poppy.security.PoppyScopes;
import com.museatlas.poppy.transport.PoppyEndpoints;
import com.museatlas.poppy.transport.SecureChannelCrypto;
import com.museatlas.poppy.transport.SecureEnvelopeCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.SecretKey;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simulated external peer agent "Orion Concierge" (agent://orion-concierge), the responder side of
 * POPPY A2A: agent card, handshake, sealed messaging and delegated task execution.
 */
@RestController
@RequestMapping("/peers/orion")
public class OrionConciergeAgentController {

    private static final Logger log = LoggerFactory.getLogger(OrionConciergeAgentController.class);
    static final AgentRef SELF = new AgentRef("agent://orion-concierge", "Orion Concierge", null);
    private static final List<String> CAPABILITIES = List.of(
            "task.delegation", "task.status-polling", "secure-messaging.x25519-a256gcm",
            "task.streaming", "payments.escrow");

    private final PoppyEndpoints endpoints;
    private final PoppyAuthProperties auth;
    private final SecureEnvelopeCodec codec;
    private final OrionTaskEngine engine;
    private final Map<String, PeerChannel> channels = new ConcurrentHashMap<>();

    public OrionConciergeAgentController(PoppyEndpoints endpoints, PoppyAuthProperties auth,
                                         SecureEnvelopeCodec codec, OrionTaskEngine engine) {
        this.endpoints = endpoints;
        this.auth = auth;
        this.codec = codec;
        this.engine = engine;
    }

    @GetMapping("/.well-known/poppy-agent-card.json")
    public AgentCard card() {
        PoppyLog.of(log, PoppyPhase.A2A_DISCOVERY).info("⇐ serving agent card for {}", SELF.agentId());
        return new AgentCard(SELF.agentId(), SELF.displayName(),
                "Concierge agent for dining and experiences in Lisbon", "Orion Hospitality Labs (fictional)",
                List.of("1.0"),
                Map.of("handshake", endpoints.orionBase() + "/a2a/handshake",
                        "messages", endpoints.orionBase() + "/a2a/messages"),
                CAPABILITIES,
                List.of(new AgentCard.Skill("dining.reserve", "Restaurant reservation",
                                "Find and book a restaurant matching constraints",
                                List.of("date", "time", "partySize", "district", "dietary", "ambience", "guestName")),
                        new AgentCard.Skill("tour.book", "Guided tours", "Book a licensed local guide",
                                List.of("date", "language", "partySize"))),
                new AgentCard.AuthRequirements(auth.issuer(), PoppyScopes.AUD_ORION,
                        Map.of("handshake", PoppyScopes.A2A_HANDSHAKE, "message", PoppyScopes.A2A_MESSAGE,
                                "delegate", PoppyScopes.A2A_DELEGATE),
                        List.of(PoppyScopes.TOKEN_TYPE_ACCESS + " (delegated, with act claim)")));
    }

    @PostMapping("/a2a/handshake")
    public HandshakeResponse handshake(@RequestBody HandshakeRequest hello, @AuthenticationPrincipal Jwt jwt) {
        AudienceGuard.requireAudience(jwt, PoppyScopes.AUD_ORION);
        AudienceGuard.requireScope(jwt, PoppyScopes.A2A_HANDSHAKE);
        String actor = AudienceGuard.actor(jwt);
        if (actor == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "POPPY A2A requires a delegated token (act claim)");
        }
        if (!hello.poppyVersions().contains(PoppyHeaders.POPPY_VERSION)
                || !SecureChannelCrypto.KEY_AGREEMENT.equals(hello.keyAgreement())
                || !SecureChannelCrypto.CIPHER_SUITE.equals(hello.cipherSuite())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unsupported version or cipher suite");
        }
        PoppyLog.of(log, PoppyPhase.A2A_HANDSHAKE).kv("initiator", hello.initiator().agentId())
                .kv("versions", hello.poppyVersions()).kv("offered", hello.offeredCapabilities())
                .info("⇐ HELLO from {} (versions {}, {} / {}) acting for {}", hello.initiator().agentId(),
                        hello.poppyVersions(), hello.keyAgreement(), hello.cipherSuite(), jwt.getSubject());

        List<String> agreed = new ArrayList<>(hello.offeredCapabilities());
        agreed.retainAll(CAPABILITIES);
        String channelId = "ch-" + UUID.randomUUID().toString().substring(0, 8);
        KeyPair ephemeral = SecureChannelCrypto.generateEphemeralKeyPair();
        String nonce = SecureChannelCrypto.newNonce();
        SecretKey key = SecureChannelCrypto.deriveChannelKey(ephemeral.getPrivate(),
                SecureChannelCrypto.decodePublicKey(hello.ephemeralPublicKey()), hello.nonce(), nonce, channelId);
        Instant expiresAt = Instant.now().plus(Duration.ofMinutes(10));
        channels.put(channelId, new PeerChannel(channelId, key, hello.initiator(), jwt.getSubject(), actor, expiresAt));

        PoppyLog.of(log, PoppyPhase.A2A_HANDSHAKE).kv("channelId", channelId).kv("agreed", agreed)
                .kv("keyFingerprint", SecureChannelCrypto.fingerprint(key))
                .info("⇒ WELCOME channel {} - agreed {} - channel key fingerprint {}", channelId, agreed,
                        SecureChannelCrypto.fingerprint(key));
        return new HandshakeResponse(channelId, PoppyHeaders.POPPY_VERSION, SELF, agreed,
                SecureChannelCrypto.encodePublicKey(ephemeral.getPublic()), nonce,
                SecureChannelCrypto.keyConfirmation(key, channelId), expiresAt);
    }

    @PostMapping("/a2a/messages")
    public PoppyEnvelope message(@RequestBody PoppyEnvelope envelope, @AuthenticationPrincipal Jwt jwt) {
        AudienceGuard.requireAudience(jwt, PoppyScopes.AUD_ORION);
        AudienceGuard.requireScope(jwt, PoppyScopes.A2A_MESSAGE);
        PeerChannel channel = channels.get(envelope.channelId());
        if (channel == null || !channel.open || channel.expiresAt.isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.GONE, "unknown, closed or expired channel");
        }
        if (!channel.initiator.agentId().equals(envelope.from().agentId()) || !jwt.getSubject().equals(channel.subject)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "envelope sender does not own this channel");
        }
        long seq = envelope.payload().seq();
        if (seq <= channel.lastInboundSeq.get()) {
            PoppyLog.of(log, PoppyPhase.A2A_SECURE_MESSAGE).kv("seq", seq).warn("✘ replayed envelope seq={} rejected", seq);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "replay detected");
        }
        A2AMessage message;
        try {
            message = codec.open(channel.key, envelope);
        } catch (SecurityException e) {
            PoppyLog.of(log, PoppyPhase.A2A_SECURE_MESSAGE).warn("✘ {}", e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "envelope authentication failed");
        }
        channel.lastInboundSeq.set(seq);

        try (var ignored = TraceContext.phase(envelope.phase())) {
            PoppyLog.of(log, envelope.phase()).kv("channelId", channel.channelId).kv("seq", seq)
                    .kv("kind", message.kind()).kv("messageId", envelope.messageId())
                    .info("⇐ envelope {} seq={} decrypted & authenticated (AES-256-GCM, AAD-bound header): {}",
                            envelope.messageId().substring(0, 8), seq, message.kind());
            A2AMessage reply = switch (message.kind()) {
                case TASK_DELEGATE -> delegate(channel, jwt, message);
                case TASK_STATUS_QUERY -> status(message);
                case CHANNEL_CLOSE -> {
                    channel.open = false;
                    PoppyLog.of(log, PoppyPhase.A2A_CLOSE).kv("channelId", channel.channelId)
                            .info("Channel {} closed at initiator's request; key material discarded", channel.channelId);
                    yield new A2AMessage(A2AMessage.Kind.CHANNEL_CLOSED, null, Map.of("channelId", channel.channelId));
                }
                default -> new A2AMessage(A2AMessage.Kind.ERROR, message.taskId(), Map.of("error", "unsupported kind"));
            };
            return codec.seal(channel.key, channel.channelId, channel.outboundSeq.incrementAndGet(), SELF,
                    channel.initiator, envelope.phase(), MessageType.RESPONSE, envelope.messageId(), reply);
        }
    }

    @SuppressWarnings("unchecked")
    private A2AMessage delegate(PeerChannel channel, Jwt jwt, A2AMessage message) {
        AudienceGuard.requireScope(jwt, PoppyScopes.A2A_DELEGATE);
        String skill = String.valueOf(message.body().get("skill"));
        Map<String, Object> input = (Map<String, Object>) message.body().getOrDefault("input", Map.of());
        OrionTaskEngine.Task task = engine.submit(skill, input, channel.subject, channel.actor);
        return new A2AMessage(A2AMessage.Kind.TASK_ACCEPTED, task.id(),
                Map.of("state", task.state().name(), "estimatedSeconds", 1));
    }

    private A2AMessage status(A2AMessage message) {
        OrionTaskEngine.Task task = engine.find(message.taskId());
        if (task == null) {
            return new A2AMessage(A2AMessage.Kind.ERROR, message.taskId(), Map.of("error", "unknown task"));
        }
        if (task.state() == TaskState.COMPLETED) {
            return new A2AMessage(A2AMessage.Kind.TASK_RESULT, task.id(),
                    Map.of("state", task.state().name(), "artifact", task.artifact()));
        }
        return new A2AMessage(A2AMessage.Kind.TASK_STATUS, task.id(), Map.of("state", task.state().name()));
    }
}

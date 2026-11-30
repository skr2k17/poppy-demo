package com.museatlas.poppy.a2a.client;

import com.museatlas.poppy.core.AgentSession;
import com.museatlas.poppy.core.MuseAtlasIdentity;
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
import com.museatlas.poppy.transport.SecureChannelCrypto;
import com.museatlas.poppy.transport.SecureEnvelopeCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import javax.crypto.SecretKey;
import java.security.KeyPair;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * POPPY A2A protocol service (initiator side): peer discovery, handshake with key agreement and
 * key confirmation, and sealed request/response messaging with replay protection.
 */
@Component
public class A2AProtocolService {

    private static final Logger log = LoggerFactory.getLogger(A2AProtocolService.class);

    private final RestClient http;
    private final SecureEnvelopeCodec codec;

    public A2AProtocolService(RestClient poppyRestClient, SecureEnvelopeCodec codec) {
        this.http = poppyRestClient;
        this.codec = codec;
    }

    public AgentCard discover(String peerBase) {
        try (var ignored = TraceContext.phase(PoppyPhase.A2A_DISCOVERY)) {
            AgentCard card = http.get().uri(peerBase + "/.well-known/poppy-agent-card.json")
                    .retrieve().body(AgentCard.class);
            PoppyLog.of(log, PoppyPhase.A2A_DISCOVERY).kv("peer", card.agentId()).kv("versions", card.poppyVersions())
                    .kv("capabilities", card.capabilities())
                    .kv("skills", card.skills().stream().map(AgentCard.Skill::id).toList())
                    .info("Discovered peer '{}' ({}) - POPPY {}, skills {}, auth audience '{}'", card.name(),
                            card.agentId(), card.poppyVersions(),
                            card.skills().stream().map(AgentCard.Skill::id).toList(), card.authentication().audience());
            if (!card.poppyVersions().contains(PoppyHeaders.POPPY_VERSION)) {
                throw new IllegalStateException("peer does not speak POPPY " + PoppyHeaders.POPPY_VERSION);
            }
            return card;
        }
    }

    public ClientChannel handshake(AgentSession session, AgentCard card, String bearer, List<String> offered) {
        try (var ignored = TraceContext.phase(PoppyPhase.A2A_HANDSHAKE)) {
            KeyPair ephemeral = SecureChannelCrypto.generateEphemeralKeyPair();
            String nonce = SecureChannelCrypto.newNonce();
            HandshakeRequest hello = new HandshakeRequest(List.of(PoppyHeaders.POPPY_VERSION), session.id(),
                    MuseAtlasIdentity.REF, offered, SecureChannelCrypto.KEY_AGREEMENT, SecureChannelCrypto.CIPHER_SUITE,
                    SecureChannelCrypto.encodePublicKey(ephemeral.getPublic()), nonce);
            PoppyLog.of(log, PoppyPhase.A2A_HANDSHAKE).kv("offered", offered)
                    .info("→ HELLO to {} offering {} with ephemeral {} key", card.agentId(), offered,
                            SecureChannelCrypto.KEY_AGREEMENT);
            HandshakeResponse welcome = http.post().uri(card.endpoints().get("handshake"))
                    .headers(h -> h.setBearerAuth(bearer))
                    .body(hello)
                    .retrieve().body(HandshakeResponse.class);

            SecretKey key = SecureChannelCrypto.deriveChannelKey(ephemeral.getPrivate(),
                    SecureChannelCrypto.decodePublicKey(welcome.ephemeralPublicKey()), nonce, welcome.nonce(),
                    welcome.channelId());
            if (!SecureChannelCrypto.constantTimeEquals(
                    SecureChannelCrypto.keyConfirmation(key, welcome.channelId()), welcome.keyConfirmation())) {
                throw new SecurityException("A2A key confirmation failed - possible MITM");
            }
            String fingerprint = SecureChannelCrypto.fingerprint(key);
            PoppyLog.of(log, PoppyPhase.A2A_HANDSHAKE).kv("channelId", welcome.channelId())
                    .kv("agreed", welcome.agreedCapabilities()).kv("keyFingerprint", fingerprint)
                    .kv("expiresAt", welcome.expiresAt())
                    .info("← WELCOME channel {} (POPPY {}), key confirmation ✔, fingerprint {} - secure channel established",
                            welcome.channelId(), welcome.poppyVersion(), fingerprint);
            return new ClientChannel(welcome.channelId(), key, fingerprint,
                    new AgentRef(card.agentId(), card.name(), card.endpoints().get("messages")),
                    card.endpoints().get("messages"), bearer, welcome.agreedCapabilities(),
                    new AtomicLong(0), new AtomicLong(0));
        }
    }

    /** Seals {@code message}, posts it on the channel and returns the opened reply. */
    public A2AMessage send(ClientChannel channel, PoppyPhase phase, A2AMessage message) {
        try (var ignored = TraceContext.phase(phase)) {
            PoppyEnvelope envelope = codec.seal(channel.key(), channel.channelId(), channel.outboundSeq().incrementAndGet(),
                    MuseAtlasIdentity.REF, channel.peer(), phase, MessageType.REQUEST, null, message);
            PoppyLog.of(log, phase).kv("channelId", channel.channelId()).kv("seq", envelope.payload().seq())
                    .kv("kind", message.kind()).kv("messageId", envelope.messageId())
                    .kv("ciphertextBytes", envelope.payload().ciphertext().length())
                    .info("→ sealed envelope {} seq={} [{}] ({} B ciphertext)", envelope.messageId().substring(0, 8),
                            envelope.payload().seq(), message.kind(), envelope.payload().ciphertext().length());
            PoppyEnvelope reply = http.post().uri(channel.messagesEndpoint())
                    .headers(h -> h.setBearerAuth(channel.bearerToken()))
                    .body(envelope)
                    .retrieve().body(PoppyEnvelope.class);
            if (reply == null || !envelope.messageId().equals(reply.correlationId())) {
                throw new SecurityException("reply is not correlated with request " + envelope.messageId());
            }
            if (reply.payload().seq() <= channel.lastInboundSeq().get()) {
                throw new SecurityException("replayed reply seq " + reply.payload().seq());
            }
            channel.lastInboundSeq().set(reply.payload().seq());
            A2AMessage opened = codec.open(channel.key(), reply);
            PoppyLog.of(log, phase).kv("seq", reply.payload().seq()).kv("kind", opened.kind())
                    .info("← reply seq={} decrypted & verified: {} {}", reply.payload().seq(), opened.kind(),
                            opened.body() == null ? "" : opened.body().getOrDefault("state", ""));
            return opened;
        }
    }
}

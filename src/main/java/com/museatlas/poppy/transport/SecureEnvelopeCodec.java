package com.museatlas.poppy.transport;

import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.AgentRef;
import com.museatlas.poppy.protocol.MessageType;
import com.museatlas.poppy.protocol.PoppyEnvelope;
import com.museatlas.poppy.protocol.PoppyHeaders;
import com.museatlas.poppy.protocol.a2a.A2AMessage;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.SecretKey;
import java.time.Instant;
import java.util.UUID;

/** Seals and opens POPPY envelopes. Shared by Muse Atlas and the peer agent. */
@Component
public class SecureEnvelopeCodec {

    private final JsonMapper json;

    public SecureEnvelopeCodec(JsonMapper json) {
        this.json = json;
    }

    public PoppyEnvelope seal(SecretKey key, String channelId, long seq, AgentRef from, AgentRef to,
                              PoppyPhase phase, MessageType type, String correlationId, A2AMessage message) {
        PoppyEnvelope.SecurePayload placeholder = new PoppyEnvelope.SecurePayload(
                SecureChannelCrypto.CIPHER_SUITE, seq, null, null);
        PoppyEnvelope header = new PoppyEnvelope(PoppyHeaders.POPPY_VERSION, UUID.randomUUID().toString(),
                correlationId, channelId, TraceContext.traceId(), TraceContext.sessionId(), Instant.now(),
                from, to, phase, type, placeholder);
        String[] sealed = SecureChannelCrypto.seal(key, json.writeValueAsBytes(message), header.associatedData());
        return new PoppyEnvelope(header.poppyVersion(), header.messageId(), header.correlationId(), header.channelId(),
                header.traceId(), header.sessionId(), header.timestamp(), from, to, phase, type,
                new PoppyEnvelope.SecurePayload(SecureChannelCrypto.CIPHER_SUITE, seq, sealed[0], sealed[1]));
    }

    public A2AMessage open(SecretKey key, PoppyEnvelope envelope) {
        byte[] plaintext = SecureChannelCrypto.open(key, envelope.payload().iv(), envelope.payload().ciphertext(),
                envelope.associatedData());
        return json.readValue(plaintext, A2AMessage.class);
    }
}

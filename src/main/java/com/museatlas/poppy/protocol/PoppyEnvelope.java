package com.museatlas.poppy.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.museatlas.poppy.observability.PoppyPhase;

import java.time.Instant;

/**
 * POPPY 1.0 secure messaging envelope used on an established A2A channel.
 *
 * <p>Routing and trace headers travel in clear text so intermediaries can route and observe; the
 * business payload is sealed in {@link SecurePayload}. The header fields are bound to the
 * ciphertext as AES-GCM additional authenticated data (see {@link #associatedData()}), so they
 * cannot be altered in transit without the receiver detecting it.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PoppyEnvelope(
        String poppyVersion,
        String messageId,
        String correlationId,
        String channelId,
        String traceId,
        String sessionId,
        Instant timestamp,
        AgentRef from,
        AgentRef to,
        PoppyPhase phase,
        MessageType type,
        SecurePayload payload) {

    /** Canonical AAD string. Both sides must compute it identically. */
    public String associatedData() {
        return String.join("|",
                poppyVersion, messageId, channelId, from.agentId(), to.agentId(),
                phase.name(), type.name(), Long.toString(payload.seq()));
    }

    /**
     * @param alg        content-encryption suite identifier
     * @param seq        strictly increasing per-direction sequence number (replay protection)
     * @param iv         base64url 96-bit GCM nonce
     * @param ciphertext base64url ciphertext || 128-bit tag
     */
    public record SecurePayload(String alg, long seq, String iv, String ciphertext) {
    }
}

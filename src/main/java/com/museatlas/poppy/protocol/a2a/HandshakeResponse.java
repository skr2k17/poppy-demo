package com.museatlas.poppy.protocol.a2a;

import com.museatlas.poppy.protocol.AgentRef;

import java.time.Instant;
import java.util.List;

/**
 * POPPY A2A handshake acceptance (WELCOME).
 *
 * @param keyConfirmation HMAC-SHA256(channelKey, "poppy-key-confirm|" + channelId), base64url. Lets the
 *                        initiator prove both sides derived the same key before sending any payload.
 */
public record HandshakeResponse(
        String channelId,
        String poppyVersion,
        AgentRef responder,
        List<String> agreedCapabilities,
        String ephemeralPublicKey,
        String nonce,
        String keyConfirmation,
        Instant expiresAt) {
}

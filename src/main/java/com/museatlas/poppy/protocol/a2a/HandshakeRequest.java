package com.museatlas.poppy.protocol.a2a;

import com.museatlas.poppy.protocol.AgentRef;

import java.util.List;

/**
 * POPPY A2A handshake (HELLO). Carries the initiator's ephemeral X25519 public key and nonce;
 * the channel key is derived with HKDF-SHA256 over the ECDH shared secret.
 */
public record HandshakeRequest(
        List<String> poppyVersions,
        String sessionId,
        AgentRef initiator,
        List<String> offeredCapabilities,
        String keyAgreement,
        String cipherSuite,
        String ephemeralPublicKey,
        String nonce) {
}

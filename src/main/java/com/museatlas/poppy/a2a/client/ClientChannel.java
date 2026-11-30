package com.museatlas.poppy.a2a.client;

import com.museatlas.poppy.protocol.AgentRef;

import javax.crypto.SecretKey;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Initiator-side state of an established POPPY A2A channel. */
public record ClientChannel(String channelId, SecretKey key, String keyFingerprint, AgentRef peer,
                            String messagesEndpoint, String bearerToken, List<String> agreedCapabilities,
                            AtomicLong outboundSeq, AtomicLong lastInboundSeq) {
}

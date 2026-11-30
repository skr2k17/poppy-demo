package com.museatlas.poppy.a2a.peer;

import com.museatlas.poppy.protocol.AgentRef;

import javax.crypto.SecretKey;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

/** Responder-side state of an established POPPY A2A channel. */
final class PeerChannel {
    final String channelId;
    final SecretKey key;
    final AgentRef initiator;
    final String subject;
    final String actor;
    final Instant expiresAt;
    final AtomicLong lastInboundSeq = new AtomicLong(0);
    final AtomicLong outboundSeq = new AtomicLong(0);
    volatile boolean open = true;

    PeerChannel(String channelId, SecretKey key, AgentRef initiator, String subject, String actor, Instant expiresAt) {
        this.channelId = channelId;
        this.key = key;
        this.initiator = initiator;
        this.subject = subject;
        this.actor = actor;
        this.expiresAt = expiresAt;
    }
}

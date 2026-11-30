package com.museatlas.poppy.security.client;

import java.time.Instant;
import java.util.Set;

/** The user's delegation grant held by Muse Atlas (never forwarded as-is to downstream systems). */
public record UserGrant(String subject, String name, String email, String accessToken, Set<String> scopes,
                        Instant expiresAt) {
}

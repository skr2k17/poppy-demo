package com.museatlas.poppy.protocol.a2a;

import java.util.List;
import java.util.Map;

/**
 * POPPY agent card, published at {@code <agent-base>/.well-known/poppy-agent-card.json}.
 * Peers discover it before any authenticated traffic.
 */
public record AgentCard(
        String agentId,
        String name,
        String description,
        String provider,
        List<String> poppyVersions,
        Map<String, String> endpoints,
        List<String> capabilities,
        List<Skill> skills,
        AuthRequirements authentication) {

    public record Skill(String id, String name, String description, List<String> inputFields) {
    }

    /**
     * @param issuer         trusted OAuth issuer
     * @param audience       value the access token's {@code aud} must contain
     * @param requiredScopes scopes per operation
     * @param tokenTypes     accepted token types (POPPY requires delegated tokens with an {@code act} claim)
     */
    public record AuthRequirements(String issuer, String audience, Map<String, String> requiredScopes,
                                   List<String> tokenTypes) {
    }
}

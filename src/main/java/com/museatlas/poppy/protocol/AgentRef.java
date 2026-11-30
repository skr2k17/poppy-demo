package com.museatlas.poppy.protocol;

/**
 * A POPPY agent reference.
 *
 * @param agentId     stable URI-style identifier, e.g. {@code agent://muse-atlas}
 * @param displayName human-readable name
 * @param endpoint    base URL where the agent accepts POPPY traffic (may be null for the caller)
 */
public record AgentRef(String agentId, String displayName, String endpoint) {

    /** Short name used for the {@code sourceAgent}/{@code targetSystem} MDC attributes. */
    public String shortName() {
        return agentId.startsWith("agent://") ? agentId.substring("agent://".length()) : agentId;
    }
}

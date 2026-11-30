package com.museatlas.poppy.protocol.web;

import java.util.List;
import java.util.Map;

/**
 * POPPY web-agent access policy, published by a website at {@code /.well-known/poppy-agent.json}.
 * It complements robots.txt with agent-specific rules: what may be browsed, what may be
 * interacted with, under which OAuth audience/scopes, and how politely.
 */
public record AgentAccessPolicy(
        String site,
        String poppyVersion,
        boolean agentsWelcome,
        List<String> allow,
        List<String> disallow,
        int crawlDelayMillis,
        int requestsPerMinute,
        List<String> structuredData,
        Interaction interaction,
        Map<String, String> contact) {

    public record Interaction(boolean requiresAuthentication, String audience, List<String> scopes,
                              List<String> permittedActions) {
    }
}

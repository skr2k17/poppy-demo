package com.museatlas.poppy.mcp.server;

import java.time.Instant;
import java.util.Map;

/** Server-side state for one MCP connection ({@code Mcp-Session-Id}). */
public record McpServerSession(String id, String clientName, String protocolVersion,
                               Map<String, Object> clientCapabilities, String samplingCallbackUrl,
                               String subject, String actor, Instant createdAt) {

    public boolean supportsSampling() {
        return clientCapabilities.containsKey("sampling") && samplingCallbackUrl != null;
    }
}

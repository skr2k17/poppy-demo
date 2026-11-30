package com.museatlas.poppy.mcp.client;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Client-side state of an initialized MCP session. */
public record McpConnection(String endpoint, String sessionId, String protocolVersion,
                            Map<String, Object> serverCapabilities, Map<String, Object> serverInfo,
                            String bearerToken, AtomicLong requestIds) {

    public String serverName() {
        return String.valueOf(serverInfo.getOrDefault("name", "mcp-server"));
    }
}

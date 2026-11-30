package com.museatlas.poppy.protocol.mcp;

import java.util.Map;

/** Tool definition as returned by {@code tools/list}. */
public record McpToolDescriptor(String name, String title, String description, Map<String, Object> inputSchema) {
}

package com.museatlas.poppy.mcp.client;

import com.museatlas.poppy.core.MuseAtlasIdentity;
import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.PoppyHeaders;
import com.museatlas.poppy.protocol.mcp.JsonRpcRequest;
import com.museatlas.poppy.protocol.mcp.JsonRpcResponse;
import com.museatlas.poppy.protocol.mcp.McpProtocol;
import com.museatlas.poppy.protocol.mcp.McpToolDescriptor;
import com.museatlas.poppy.security.PoppyScopes;
import com.museatlas.poppy.transport.PoppyEndpoints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * MCP Communication Gateway - Muse Atlas's MCP client.
 * Implements the MCP lifecycle (initialize → initialized → operation → shutdown) over HTTP.
 */
@Component
public class McpClientGateway {

    private static final Logger log = LoggerFactory.getLogger(McpClientGateway.class);

    private final RestClient http;
    private final PoppyEndpoints endpoints;
    private final JsonMapper json;

    public McpClientGateway(RestClient poppyRestClient, PoppyEndpoints endpoints, JsonMapper json) {
        this.http = poppyRestClient;
        this.endpoints = endpoints;
        this.json = json;
    }

    public McpConnection connect(String endpoint, String bearer) {
        try (var ignored = TraceContext.phase(PoppyPhase.MCP_INITIALIZE)) {
            Map<String, Object> capabilities = Map.of(
                    "sampling", Map.of(),
                    "roots", Map.of("listChanged", false),
                    "experimental", Map.of(McpProtocol.POPPY_SAMPLING_CALLBACK_CAPABILITY, Map.of(
                            "url", endpoints.samplingCallback(), "audience", PoppyScopes.AUD_MUSE_ATLAS)));
            JsonRpcRequest request = JsonRpcRequest.of(1, McpProtocol.INITIALIZE, Map.of(
                    "protocolVersion", McpProtocol.PROTOCOL_VERSION,
                    "capabilities", capabilities,
                    "clientInfo", Map.of("name", MuseAtlasIdentity.CLIENT_ID, "title", "Muse Atlas", "version", "1.0.0")));
            PoppyLog.of(log, PoppyPhase.MCP_INITIALIZE).kv("protocolVersion", McpProtocol.PROTOCOL_VERSION)
                    .kv("clientCapabilities", capabilities.keySet())
                    .info("→ initialize (protocol {}, offering client capabilities {})",
                            McpProtocol.PROTOCOL_VERSION, capabilities.keySet());
            ResponseEntity<JsonRpcResponse> response = http.post().uri(endpoint)
                    .headers(h -> h.setBearerAuth(bearer))
                    .body(request)
                    .retrieve()
                    .toEntity(JsonRpcResponse.class);
            JsonRpcResponse body = requireSuccess(response.getBody(), McpProtocol.INITIALIZE);
            String sessionId = response.getHeaders().getFirst(PoppyHeaders.MCP_SESSION_ID);
            @SuppressWarnings("unchecked")
            McpConnection connection = new McpConnection(endpoint, sessionId,
                    String.valueOf(body.result().get("protocolVersion")),
                    (Map<String, Object>) body.result().get("capabilities"),
                    (Map<String, Object>) body.result().get("serverInfo"),
                    bearer, new AtomicLong(1));
            PoppyLog.of(log, PoppyPhase.MCP_INITIALIZE).kv("mcpSession", sessionId)
                    .kv("serverCapabilities", connection.serverCapabilities().keySet())
                    .info("← initialized with '{}' v{} - session {}, protocol {}, server capabilities {}",
                            connection.serverName(), connection.serverInfo().get("version"), sessionId,
                            connection.protocolVersion(), connection.serverCapabilities().keySet());

            http.post().uri(endpoint).headers(h -> headers(h, connection))
                    .body(JsonRpcRequest.notification(McpProtocol.NOTIFICATION_INITIALIZED))
                    .retrieve().toBodilessEntity();
            PoppyLog.of(log, PoppyPhase.MCP_INITIALIZE).info("→ notifications/initialized sent - entering operation phase");
            return connection;
        }
    }

    public List<McpToolDescriptor> listTools(McpConnection connection) {
        Map<String, Object> result = rpc(connection, McpProtocol.TOOLS_LIST, Map.of(), PoppyPhase.MCP_TOOL_DISCOVERY);
        List<McpToolDescriptor> tools = json.convertValue(result.get("tools"),
                json.getTypeFactory().constructCollectionType(List.class, McpToolDescriptor.class));
        tools.forEach(t -> PoppyLog.of(log, PoppyPhase.MCP_TOOL_DISCOVERY).kv("tool", t.name())
                .info("  • tool '{}' - {} (input: {})", t.name(), t.description(),
                        ((Map<?, ?>) t.inputSchema().get("properties")).keySet()));
        return tools;
    }

    public Map<String, Object> callTool(McpConnection connection, String name, Map<String, Object> arguments) {
        PoppyLog.of(log, PoppyPhase.MCP_TOOL_EXEC).kv("tool", name).kv("arguments", arguments)
                .info("→ tools/call '{}' with {}", name, arguments);
        Map<String, Object> result = rpc(connection, McpProtocol.TOOLS_CALL,
                Map.of("name", name, "arguments", arguments), PoppyPhase.MCP_TOOL_EXEC);
        if (Boolean.TRUE.equals(result.get("isError"))) {
            throw new IllegalStateException("tool " + name + " failed: " + result.get("content"));
        }
        PoppyLog.of(log, PoppyPhase.MCP_TOOL_EXEC).kv("tool", name)
                .info("← '{}' result: {}", name, firstText(result));
        return result;
    }

    public List<Map<String, Object>> listResources(McpConnection connection) {
        Map<String, Object> result = rpc(connection, McpProtocol.RESOURCES_LIST, Map.of(), PoppyPhase.MCP_RESOURCE_READ);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> resources = (List<Map<String, Object>>) result.get("resources");
        PoppyLog.of(log, PoppyPhase.MCP_RESOURCE_READ).kv("resourceCount", resources.size())
                .info("← {} resources available: {}", resources.size(),
                        resources.stream().map(r -> r.get("uri")).toList());
        return resources;
    }

    public String readResource(McpConnection connection, String uri) {
        PoppyLog.of(log, PoppyPhase.MCP_RESOURCE_READ).kv("uri", uri).info("→ resources/read {}", uri);
        Map<String, Object> result = rpc(connection, McpProtocol.RESOURCES_READ, Map.of("uri", uri),
                PoppyPhase.MCP_RESOURCE_READ);
        @SuppressWarnings("unchecked")
        Map<String, Object> first = ((List<Map<String, Object>>) result.get("contents")).getFirst();
        PoppyLog.of(log, PoppyPhase.MCP_RESOURCE_READ).kv("mimeType", first.get("mimeType"))
                .info("← {} ({}, {} chars)", uri, first.get("mimeType"), String.valueOf(first.get("text")).length());
        return String.valueOf(first.get("text"));
    }

    @SuppressWarnings("unchecked")
    public String getPrompt(McpConnection connection, String name, Map<String, Object> arguments) {
        Map<String, Object> listed = rpc(connection, McpProtocol.PROMPTS_LIST, Map.of(), PoppyPhase.MCP_PROMPT_GET);
        PoppyLog.of(log, PoppyPhase.MCP_PROMPT_GET)
                .info("← prompt templates available: {}",
                        ((List<Map<String, Object>>) listed.get("prompts")).stream().map(p -> p.get("name")).toList());
        PoppyLog.of(log, PoppyPhase.MCP_PROMPT_GET).kv("prompt", name).info("→ prompts/get '{}' {}", name, arguments);
        Map<String, Object> result = rpc(connection, McpProtocol.PROMPTS_GET,
                Map.of("name", name, "arguments", arguments), PoppyPhase.MCP_PROMPT_GET);
        Map<String, Object> message = ((List<Map<String, Object>>) result.get("messages")).getFirst();
        String text = String.valueOf(((Map<String, Object>) message.get("content")).get("text"));
        PoppyLog.of(log, PoppyPhase.MCP_PROMPT_GET).info("← rendered prompt: \"{}\"", text);
        return text;
    }

    public void close(McpConnection connection) {
        try (var ignored = TraceContext.phase(PoppyPhase.MCP_SHUTDOWN)) {
            PoppyLog.of(log, PoppyPhase.MCP_SHUTDOWN).kv("mcpSession", connection.sessionId())
                    .info("→ terminating MCP session {} (HTTP DELETE)", connection.sessionId());
            http.delete().uri(connection.endpoint()).headers(h -> headers(h, connection)).retrieve().toBodilessEntity();
        }
    }

    private Map<String, Object> rpc(McpConnection connection, String method, Map<String, Object> params,
                                    PoppyPhase phase) {
        try (var ignored = TraceContext.phase(phase)) {
            JsonRpcRequest request = JsonRpcRequest.of(connection.requestIds().incrementAndGet(), method, params);
            JsonRpcResponse response = http.post().uri(connection.endpoint())
                    .headers(h -> headers(h, connection))
                    .body(request)
                    .retrieve()
                    .body(JsonRpcResponse.class);
            return requireSuccess(response, method).result();
        }
    }

    private static void headers(org.springframework.http.HttpHeaders h, McpConnection connection) {
        h.setBearerAuth(connection.bearerToken());
        h.set(PoppyHeaders.MCP_SESSION_ID, connection.sessionId());
        h.set(PoppyHeaders.MCP_PROTOCOL_VERSION, connection.protocolVersion());
    }

    private static JsonRpcResponse requireSuccess(JsonRpcResponse response, String method) {
        if (response == null) {
            throw new IllegalStateException(method + ": empty response");
        }
        if (response.hasError()) {
            throw new IllegalStateException(method + " failed: [" + response.error().code() + "] "
                    + response.error().message());
        }
        return response;
    }

    @SuppressWarnings("unchecked")
    static String firstText(Map<String, Object> result) {
        List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        return content == null || content.isEmpty() ? "" : String.valueOf(content.getFirst().get("text"));
    }
}

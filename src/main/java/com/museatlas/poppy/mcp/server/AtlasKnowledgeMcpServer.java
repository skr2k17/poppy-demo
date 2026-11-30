package com.museatlas.poppy.mcp.server;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.PoppyHeaders;
import com.museatlas.poppy.protocol.mcp.JsonRpcRequest;
import com.museatlas.poppy.protocol.mcp.JsonRpcResponse;
import com.museatlas.poppy.protocol.mcp.JsonRpcResponse.JsonRpcError;
import com.museatlas.poppy.protocol.mcp.McpProtocol;
import com.museatlas.poppy.security.AudienceGuard;
import com.museatlas.poppy.security.PoppyScopes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simulated MCP server "atlas-knowledge-mcp": JSON-RPC 2.0 over a single HTTP endpoint with
 * MCP Streamable-HTTP session semantics ({@code Mcp-Session-Id}, {@code MCP-Protocol-Version}).
 *
 * <p>POPPY additions: the bearer token must be audience-bound to {@code mcp://atlas-knowledge}, and every
 * JSON-RPC method maps to a required scope.
 */
@RestController
@RequestMapping("/mcp")
public class AtlasKnowledgeMcpServer {

    private static final Logger log = LoggerFactory.getLogger(AtlasKnowledgeMcpServer.class);

    private static final Map<String, String> METHOD_SCOPES = Map.of(
            McpProtocol.TOOLS_LIST, PoppyScopes.MCP_TOOLS_READ,
            McpProtocol.TOOLS_CALL, PoppyScopes.MCP_TOOLS_EXECUTE,
            McpProtocol.RESOURCES_LIST, PoppyScopes.MCP_RESOURCES_READ,
            McpProtocol.RESOURCES_READ, PoppyScopes.MCP_RESOURCES_READ,
            McpProtocol.PROMPTS_LIST, PoppyScopes.MCP_PROMPTS_READ,
            McpProtocol.PROMPTS_GET, PoppyScopes.MCP_PROMPTS_READ);

    private final McpToolCatalog catalog;
    private final Map<String, McpServerSession> sessions = new ConcurrentHashMap<>();

    public AtlasKnowledgeMcpServer(McpToolCatalog catalog) {
        this.catalog = catalog;
    }

    @PostMapping
    public ResponseEntity<JsonRpcResponse> handle(@RequestBody JsonRpcRequest request,
                                                  @RequestHeader(value = PoppyHeaders.MCP_SESSION_ID, required = false) String sessionId,
                                                  @AuthenticationPrincipal Jwt jwt) {
        AudienceGuard.requireAudience(jwt, PoppyScopes.AUD_MCP);

        if (McpProtocol.INITIALIZE.equals(request.method())) {
            return initialize(request, jwt);
        }
        McpServerSession session = sessionId == null ? null : sessions.get(sessionId);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(JsonRpcResponse.failure(request.id(),
                    JsonRpcError.SESSION_NOT_FOUND, "unknown Mcp-Session-Id"));
        }
        if (request.isNotification()) {
            PoppyLog.of(log, PoppyPhase.MCP_INITIALIZE).kv("mcpSession", session.id())
                    .info("⇐ notification '{}' - session {} is now operational", request.method(), session.id());
            return ResponseEntity.accepted().build();
        }
        String requiredScope = METHOD_SCOPES.get(request.method());
        if (requiredScope != null && !AudienceGuard.hasScope(jwt, requiredScope)) {
            PoppyLog.of(log, phaseFor(request.method())).kv("requiredScope", requiredScope)
                    .warn("✘ {} denied: token lacks scope '{}'", request.method(), requiredScope);
            return ResponseEntity.ok(JsonRpcResponse.failure(request.id(), JsonRpcError.INSUFFICIENT_SCOPE,
                    "insufficient_scope: " + requiredScope));
        }
        try (var ignored = TraceContext.phase(phaseFor(request.method()))) {
            return ResponseEntity.ok(dispatch(session, request));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.ok(JsonRpcResponse.failure(request.id(), JsonRpcError.INVALID_PARAMS, e.getMessage()));
        }
    }

    @DeleteMapping
    public ResponseEntity<Void> terminate(@RequestHeader(PoppyHeaders.MCP_SESSION_ID) String sessionId,
                                          @AuthenticationPrincipal Jwt jwt) {
        AudienceGuard.requireAudience(jwt, PoppyScopes.AUD_MCP);
        McpServerSession removed = sessions.remove(sessionId);
        PoppyLog.of(log, PoppyPhase.MCP_SHUTDOWN).kv("mcpSession", sessionId)
                .info("⇐ session {} terminated by client ({} active sessions left)",
                        sessionId, sessions.size());
        return removed == null ? ResponseEntity.notFound().build() : ResponseEntity.noContent().build();
    }

    @SuppressWarnings("unchecked")
    private ResponseEntity<JsonRpcResponse> initialize(JsonRpcRequest request, Jwt jwt) {
        Map<String, Object> params = request.paramsOrEmpty();
        Map<String, Object> clientInfo = (Map<String, Object>) params.getOrDefault("clientInfo", Map.of());
        Map<String, Object> capabilities = (Map<String, Object>) params.getOrDefault("capabilities", Map.of());
        Map<String, Object> experimental = (Map<String, Object>) capabilities.getOrDefault("experimental", Map.of());
        Map<String, Object> callback = (Map<String, Object>) experimental.get(McpProtocol.POPPY_SAMPLING_CALLBACK_CAPABILITY);

        String requested = String.valueOf(params.get("protocolVersion"));
        String negotiated = McpProtocol.PROTOCOL_VERSION; // server answers with the version it supports
        McpServerSession session = new McpServerSession("mcp-" + UUID.randomUUID().toString().substring(0, 8),
                String.valueOf(clientInfo.get("name")), negotiated, capabilities,
                callback == null ? null : String.valueOf(callback.get("url")),
                jwt.getSubject(), AudienceGuard.actor(jwt), Instant.now());
        sessions.put(session.id(), session);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", negotiated);
        result.put("capabilities", Map.of(
                "tools", Map.of("listChanged", false),
                "resources", Map.of("subscribe", false, "listChanged", false),
                "prompts", Map.of("listChanged", false),
                "logging", Map.of()));
        result.put("serverInfo", Map.of("name", "atlas-knowledge-mcp", "title", "Atlas Knowledge", "version", "1.4.0"));
        result.put("instructions", "Travel knowledge for Muse Atlas. Tool itinerary.compose requires client sampling.");

        PoppyLog.of(log, PoppyPhase.MCP_INITIALIZE).kv("mcpSession", session.id()).kv("requestedVersion", requested)
                .kv("clientCapabilities", capabilities.keySet()).kv("subject", jwt.getSubject())
                .info("⇐ initialize from '{}' (protocol {}), client capabilities {} → session {} for {}",
                        session.clientName(), requested, capabilities.keySet(), session.id(), jwt.getSubject());
        return ResponseEntity.ok()
                .header(PoppyHeaders.MCP_SESSION_ID, session.id())
                .header(PoppyHeaders.MCP_PROTOCOL_VERSION, negotiated)
                .body(JsonRpcResponse.success(request.id(), result));
    }

    @SuppressWarnings("unchecked")
    private JsonRpcResponse dispatch(McpServerSession session, JsonRpcRequest request) {
        Map<String, Object> params = request.paramsOrEmpty();
        return switch (request.method()) {
            case McpProtocol.PING -> JsonRpcResponse.success(request.id(), Map.of());
            case McpProtocol.TOOLS_LIST -> {
                var tools = catalog.tools();
                PoppyLog.of(log, PoppyPhase.MCP_TOOL_DISCOVERY).kv("toolCount", tools.size())
                        .info("⇐ tools/list → {} tools advertised", tools.size());
                yield JsonRpcResponse.success(request.id(), Map.of("tools", tools));
            }
            case McpProtocol.TOOLS_CALL -> {
                String name = String.valueOf(params.get("name"));
                Map<String, Object> args = (Map<String, Object>) params.getOrDefault("arguments", Map.of());
                PoppyLog.of(log, PoppyPhase.MCP_TOOL_EXEC).kv("tool", name).kv("arguments", args)
                        .kv("subject", session.subject()).kv("actor", session.actor())
                        .info("⇐ executing tool '{}' for {} (actor {})", name, session.subject(), session.actor());
                Map<String, Object> result = catalog.call(session, name, args);
                PoppyLog.of(log, PoppyPhase.MCP_TOOL_EXEC).kv("tool", name).kv("isError", result.get("isError"))
                        .info("⇐ tool '{}' completed (isError={})", name, result.get("isError"));
                yield JsonRpcResponse.success(request.id(), result);
            }
            case McpProtocol.RESOURCES_LIST -> JsonRpcResponse.success(request.id(), Map.of("resources", catalog.resources()));
            case McpProtocol.RESOURCES_READ -> {
                String uri = String.valueOf(params.get("uri"));
                PoppyLog.of(log, PoppyPhase.MCP_RESOURCE_READ).kv("uri", uri)
                        .info("⇐ resources/read {} (scoped to {})", uri, session.subject());
                yield JsonRpcResponse.success(request.id(), catalog.read(uri, session.subject()));
            }
            case McpProtocol.PROMPTS_LIST -> JsonRpcResponse.success(request.id(), Map.of("prompts", catalog.prompts()));
            case McpProtocol.PROMPTS_GET -> {
                String name = String.valueOf(params.get("name"));
                PoppyLog.of(log, PoppyPhase.MCP_PROMPT_GET).kv("prompt", name)
                        .info("⇐ prompts/get '{}' rendered with arguments {}", name, params.get("arguments"));
                yield JsonRpcResponse.success(request.id(),
                        catalog.prompt(name, (Map<String, Object>) params.getOrDefault("arguments", Map.of())));
            }
            default -> JsonRpcResponse.failure(request.id(), JsonRpcError.METHOD_NOT_FOUND,
                    "method not found: " + request.method());
        };
    }

    private static PoppyPhase phaseFor(String method) {
        return switch (method) {
            case McpProtocol.TOOLS_LIST -> PoppyPhase.MCP_TOOL_DISCOVERY;
            case McpProtocol.TOOLS_CALL -> PoppyPhase.MCP_TOOL_EXEC;
            case McpProtocol.RESOURCES_LIST, McpProtocol.RESOURCES_READ -> PoppyPhase.MCP_RESOURCE_READ;
            case McpProtocol.PROMPTS_LIST, McpProtocol.PROMPTS_GET -> PoppyPhase.MCP_PROMPT_GET;
            default -> PoppyPhase.MCP_INITIALIZE;
        };
    }
}

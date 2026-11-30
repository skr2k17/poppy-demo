package com.museatlas.poppy.mcp.server;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.PoppyHeaders;
import com.museatlas.poppy.protocol.mcp.JsonRpcRequest;
import com.museatlas.poppy.protocol.mcp.JsonRpcResponse;
import com.museatlas.poppy.protocol.mcp.McpProtocol;
import com.museatlas.poppy.security.PoppyAuthProperties;
import com.museatlas.poppy.security.PoppyScopes;
import com.museatlas.poppy.security.TokenResponse;
import com.museatlas.poppy.security.client.OAuthTokenClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Server → client {@code sampling/createMessage}.
 *
 * <p>Transport note: in MCP Streamable HTTP, server-initiated requests travel on the SSE stream of
 * the pending POST. This demo uses POPPY's <em>sampling callback</em> binding instead: the client
 * advertises a callback URL in its {@code initialize} capabilities and the server POSTs the same
 * JSON-RPC message there, authenticated with its own service-identity token. The JSON-RPC payload is
 * identical; only the carriage differs.
 */
@Component
public class McpSamplingClient {

    private static final Logger log = LoggerFactory.getLogger(McpSamplingClient.class);
    private static final String SELF = "atlas-knowledge-mcp";

    private final RestClient http;
    private final OAuthTokenClient tokens;
    private final PoppyAuthProperties properties;
    private final AtomicLong ids = new AtomicLong(1000);
    private volatile TokenResponse cachedToken;
    private volatile Instant cachedUntil = Instant.EPOCH;

    public McpSamplingClient(RestClient poppyRestClient, OAuthTokenClient tokens, PoppyAuthProperties properties) {
        this.http = poppyRestClient;
        this.tokens = tokens;
        this.properties = properties;
    }

    public String createMessage(McpServerSession session, String systemPrompt, String userText, int maxTokens) {
        try (var ignored = TraceContext.route(SELF, "muse-atlas", PoppyPhase.MCP_SAMPLING)) {
            String bearer = serviceToken();
            JsonRpcRequest request = JsonRpcRequest.of(ids.incrementAndGet(), McpProtocol.SAMPLING_CREATE_MESSAGE, Map.of(
                    "messages", List.of(Map.of("role", "user", "content", Map.of("type", "text", "text", userText))),
                    "systemPrompt", systemPrompt,
                    "maxTokens", maxTokens,
                    "includeContext", "none",
                    "modelPreferences", Map.of(
                            "hints", List.of(Map.of("name", "muse")),
                            "intelligencePriority", 0.7, "speedPriority", 0.5)));
            PoppyLog.of(log, PoppyPhase.MCP_SAMPLING).kv("jsonRpcId", request.id()).kv("maxTokens", maxTokens)
                    .info("⇒ sampling/createMessage to client '{}' via POPPY callback (needs LLM completion for tool)",
                            session.clientName());
            JsonRpcResponse response = http.post().uri(session.samplingCallbackUrl())
                    .headers(h -> {
                        h.setBearerAuth(bearer);
                        h.set(PoppyHeaders.MCP_SESSION_ID, session.id());
                    })
                    .body(request)
                    .retrieve()
                    .body(JsonRpcResponse.class);
            if (response == null || response.hasError()) {
                throw new IllegalStateException("sampling rejected by client: "
                        + (response == null ? "empty" : response.error().message()));
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> content = (Map<String, Object>) response.result().get("content");
            String text = String.valueOf(content.get("text"));
            PoppyLog.of(log, PoppyPhase.MCP_SAMPLING).kv("model", response.result().get("model"))
                    .kv("stopReason", response.result().get("stopReason"))
                    .info("⇐ sampling result from model '{}' ({} chars, stopReason={})",
                            response.result().get("model"), text.length(), response.result().get("stopReason"));
            return text;
        }
    }

    private String serviceToken() {
        if (cachedToken != null && cachedUntil.isAfter(Instant.now())) {
            return cachedToken.accessToken();
        }
        try (var ignored = TraceContext.phase(PoppyPhase.AUTH_TOKEN_ISSUE)) {
            PoppyAuthProperties.Client self = properties.clients().get(SELF);
            TokenResponse token = tokens.clientCredentials(SELF, self.secret(), PoppyScopes.MCP_SAMPLING_CALLBACK,
                    PoppyScopes.AUD_MUSE_ATLAS);
            cachedToken = token;
            cachedUntil = Instant.now().plusSeconds(token.expiresIn() - 30);
            return token.accessToken();
        }
    }
}

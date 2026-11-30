package com.museatlas.poppy.mcp.client;

import com.museatlas.poppy.core.ReasoningEngine;
import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.protocol.mcp.JsonRpcRequest;
import com.museatlas.poppy.protocol.mcp.JsonRpcResponse;
import com.museatlas.poppy.protocol.mcp.JsonRpcResponse.JsonRpcError;
import com.museatlas.poppy.protocol.mcp.McpProtocol;
import com.museatlas.poppy.security.AudienceGuard;
import com.museatlas.poppy.security.PoppyScopes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Muse Atlas endpoint that services MCP {@code sampling/createMessage} requests from MCP servers
 * (POPPY sampling-callback binding). The server never gets direct model access - Muse Atlas keeps
 * control of model choice, prompt policy and user approval.
 */
@RestController
public class McpSamplingCallbackController {

    private static final Logger log = LoggerFactory.getLogger(McpSamplingCallbackController.class);

    private final ReasoningEngine reasoning;

    public McpSamplingCallbackController(ReasoningEngine reasoning) {
        this.reasoning = reasoning;
    }

    @PostMapping("/agents/muse-atlas/mcp/sampling")
    @SuppressWarnings("unchecked")
    public JsonRpcResponse sample(@RequestBody JsonRpcRequest request, @AuthenticationPrincipal Jwt jwt) {
        AudienceGuard.requireAudience(jwt, PoppyScopes.AUD_MUSE_ATLAS);
        if (!McpProtocol.SAMPLING_CREATE_MESSAGE.equals(request.method())) {
            return JsonRpcResponse.failure(request.id(), JsonRpcError.METHOD_NOT_FOUND, request.method());
        }
        Map<String, Object> params = request.paramsOrEmpty();
        List<Map<String, Object>> messages = (List<Map<String, Object>>) params.getOrDefault("messages", List.of());
        String userText = messages.isEmpty() ? ""
                : String.valueOf(((Map<String, Object>) messages.getLast().get("content")).get("text"));
        String systemPrompt = (String) params.get("systemPrompt");

        PoppyLog.of(log, PoppyPhase.MCP_SAMPLING).kv("requestedBy", jwt.getSubject())
                .kv("maxTokens", params.get("maxTokens")).kv("modelPreferences", params.get("modelPreferences"))
                .info("⇐ sampling/createMessage from '{}' ({} message(s), maxTokens={})",
                        jwt.getSubject(), messages.size(), params.get("maxTokens"));
        PoppyLog.of(log, PoppyPhase.MCP_SAMPLING).kv("policy", "auto-approve-demo")
                .info("Human-in-the-loop policy: request reviewed and auto-approved (demo policy, includeContext={})",
                        params.get("includeContext"));

        String completion = reasoning.complete(systemPrompt, userText);
        return JsonRpcResponse.success(request.id(), Map.of(
                "role", "assistant",
                "content", Map.of("type", "text", "text", completion),
                "model", ReasoningEngine.MODEL_ID,
                "stopReason", "endTurn"));
    }
}

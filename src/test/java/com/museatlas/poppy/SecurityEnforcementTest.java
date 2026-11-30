package com.museatlas.poppy;

import com.museatlas.poppy.a2a.client.A2AProtocolService;
import com.museatlas.poppy.a2a.client.ClientChannel;
import com.museatlas.poppy.core.AgentSession;
import com.museatlas.poppy.core.MuseAtlasIdentity;
import com.museatlas.poppy.core.SessionManager;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.protocol.MessageType;
import com.museatlas.poppy.protocol.PoppyEnvelope;
import com.museatlas.poppy.protocol.a2a.A2AMessage;
import com.museatlas.poppy.protocol.a2a.AgentCard;
import com.museatlas.poppy.protocol.mcp.JsonRpcRequest;
import com.museatlas.poppy.protocol.mcp.JsonRpcResponse;
import com.museatlas.poppy.protocol.mcp.McpProtocol;
import com.museatlas.poppy.mcp.client.McpClientGateway;
import com.museatlas.poppy.mcp.client.McpConnection;
import com.museatlas.poppy.security.PoppyScopes;
import com.museatlas.poppy.security.client.AgentCredentialManager;
import com.museatlas.poppy.transport.PoppyEndpoints;
import com.museatlas.poppy.transport.SecureEnvelopeCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "poppy.demo.auto-run=false")
class SecurityEnforcementTest {

    @Autowired SessionManager sessions;
    @Autowired AgentCredentialManager credentials;
    @Autowired McpClientGateway mcp;
    @Autowired A2AProtocolService a2a;
    @Autowired SecureEnvelopeCodec codec;
    @Autowired PoppyEndpoints endpoints;
    @Autowired RestClient poppyRestClient;

    AgentSession session;

    @BeforeEach
    void login() {
        session = sessions.open("security test");
        session.userGrant(credentials.authenticateUser(session));
    }

    @Test
    void mcpRejectsMissingToken() {
        int status = statusOf(() -> poppyRestClient.post().uri(endpoints.mcpEndpoint())
                .body(JsonRpcRequest.of(1, McpProtocol.INITIALIZE, Map.of())).retrieve().toBodilessEntity());
        assertThat(status).isEqualTo(401);
    }

    @Test
    void mcpRejectsTokenBoundToAnotherAudience() {
        String websiteToken = credentials.delegatedToken(session, PoppyScopes.AUD_WEBSITE, List.of(PoppyScopes.WEB_BROWSE));
        int status = statusOf(() -> mcp.connect(endpoints.mcpEndpoint(), websiteToken));
        assertThat(status).isEqualTo(403);
    }

    @Test
    void mcpEnforcesPerMethodScopes() {
        String readOnly = credentials.delegatedToken(session, PoppyScopes.AUD_MCP, List.of(PoppyScopes.MCP_TOOLS_READ));
        McpConnection connection = mcp.connect(endpoints.mcpEndpoint(), readOnly);
        assertThat(mcp.listTools(connection)).isNotEmpty();
        assertThatThrownBy(() -> mcp.callTool(connection, "weather.forecast", Map.of("city", "Lisbon", "month", "March")))
                .hasMessageContaining(String.valueOf(JsonRpcResponse.JsonRpcError.INSUFFICIENT_SCOPE))
                .hasMessageContaining(PoppyScopes.MCP_TOOLS_EXECUTE);
    }

    @Test
    void tokenExchangeCannotWidenToUnregisteredAudience() {
        assertThatThrownBy(() -> credentials.delegatedToken(session, "https://evil.example", List.of(PoppyScopes.WEB_BROWSE)))
                .isInstanceOf(HttpClientErrorException.class)
                .hasMessageContaining("invalid_target");
    }

    @Test
    void websiteInteractionRequiresInteractScope() {
        String browseOnly = credentials.delegatedToken(session, PoppyScopes.AUD_WEBSITE, List.of(PoppyScopes.WEB_BROWSE));
        int status = statusOf(() -> poppyRestClient.post().uri(endpoints.museumSiteBase() + "/reserve")
                .headers(h -> h.setBearerAuth(browseOnly))
                .contentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED)
                .body("museum=azulejo-atlantico").retrieve().toBodilessEntity());
        assertThat(status).isEqualTo(403);
    }

    @Test
    void a2aPeerRejectsReplayedEnvelope() {
        String token = credentials.delegatedToken(session, PoppyScopes.AUD_ORION,
                List.of(PoppyScopes.A2A_HANDSHAKE, PoppyScopes.A2A_MESSAGE, PoppyScopes.A2A_DELEGATE));
        AgentCard card = a2a.discover(endpoints.orionBase());
        ClientChannel channel = a2a.handshake(session, card, token, MuseAtlasIdentity.A2A_CAPABILITIES);

        PoppyEnvelope envelope = codec.seal(channel.key(), channel.channelId(), 1, MuseAtlasIdentity.REF, channel.peer(),
                PoppyPhase.A2A_TASK_STATUS, MessageType.REQUEST, null,
                new A2AMessage(A2AMessage.Kind.TASK_STATUS_QUERY, "task-none", Map.of()));
        int first = statusOf(() -> post(channel, envelope));
        int replay = statusOf(() -> post(channel, envelope));
        assertThat(first).isEqualTo(200);
        assertThat(replay).isEqualTo(409);
    }

    @Test
    void a2aPeerRejectsTamperedHeader() {
        String token = credentials.delegatedToken(session, PoppyScopes.AUD_ORION,
                List.of(PoppyScopes.A2A_HANDSHAKE, PoppyScopes.A2A_MESSAGE, PoppyScopes.A2A_DELEGATE));
        ClientChannel channel = a2a.handshake(session, a2a.discover(endpoints.orionBase()), token,
                MuseAtlasIdentity.A2A_CAPABILITIES);
        PoppyEnvelope sealed = codec.seal(channel.key(), channel.channelId(), 1, MuseAtlasIdentity.REF, channel.peer(),
                PoppyPhase.A2A_TASK_STATUS, MessageType.REQUEST, null,
                new A2AMessage(A2AMessage.Kind.TASK_STATUS_QUERY, "task-none", Map.of()));
        // Change the clear-text phase: it is bound into the AEAD tag, so the peer must reject it.
        PoppyEnvelope tampered = new PoppyEnvelope(sealed.poppyVersion(), sealed.messageId(), sealed.correlationId(),
                sealed.channelId(), sealed.traceId(), sealed.sessionId(), sealed.timestamp(), sealed.from(), sealed.to(),
                PoppyPhase.A2A_TASK_DELEGATE, sealed.type(), sealed.payload());
        assertThat(statusOf(() -> post(channel, tampered))).isEqualTo(400);
    }

    private Object post(ClientChannel channel, PoppyEnvelope envelope) {
        return poppyRestClient.post().uri(channel.messagesEndpoint())
                .headers(h -> h.setBearerAuth(channel.bearerToken()))
                .body(envelope).retrieve().toBodilessEntity();
    }

    private static int statusOf(Runnable call) {
        try {
            call.run();
            return 200;
        } catch (org.springframework.web.client.RestClientResponseException e) {
            HttpStatusCode code = e.getStatusCode();
            return code.value();
        }
    }

    private static int statusOf(java.util.function.Supplier<?> call) {
        return statusOf((Runnable) call::get);
    }
}

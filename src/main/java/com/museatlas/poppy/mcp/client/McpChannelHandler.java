package com.museatlas.poppy.mcp.client;

import com.museatlas.poppy.core.AgentIntent;
import com.museatlas.poppy.core.AgentSession;
import com.museatlas.poppy.core.CapabilityNegotiator;
import com.museatlas.poppy.core.Channel;
import com.museatlas.poppy.core.ChannelHandler;
import com.museatlas.poppy.core.IntentOutcome;
import com.museatlas.poppy.core.MuseAtlasIdentity;
import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.mcp.McpToolDescriptor;
import com.museatlas.poppy.security.PoppyScopes;
import com.museatlas.poppy.security.client.AgentCredentialManager;
import com.museatlas.poppy.transport.PoppyEndpoints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Fulfils MCP-channel intents: the full Agent → MCP flow. */
@Component
public class McpChannelHandler implements ChannelHandler {

    private static final Logger log = LoggerFactory.getLogger(McpChannelHandler.class);
    private static final String TARGET = "atlas-knowledge-mcp";
    private static final List<String> REQUIRED_TOOLS = List.of("weather.forecast", "events.search", "itinerary.compose");

    private final McpClientGateway gateway;
    private final AgentCredentialManager credentials;
    private final CapabilityNegotiator negotiator;
    private final PoppyEndpoints endpoints;
    private final JsonMapper json;

    public McpChannelHandler(McpClientGateway gateway, AgentCredentialManager credentials,
                             CapabilityNegotiator negotiator, PoppyEndpoints endpoints, JsonMapper json) {
        this.gateway = gateway;
        this.credentials = credentials;
        this.negotiator = negotiator;
        this.endpoints = endpoints;
        this.json = json;
    }

    @Override
    public Channel channel() {
        return Channel.MCP;
    }

    @Override
    @SuppressWarnings("unchecked")
    public IntentOutcome handle(AgentSession session, AgentIntent intent) {
        List<String> steps = new ArrayList<>();
        String city = intent.param("city");
        String month = intent.param("month");
        int days = Integer.parseInt(intent.param("days"));

        try (var hop = TraceContext.route(MuseAtlasIdentity.SHORT_NAME, TARGET, PoppyPhase.AUTH_TOKEN_EXCHANGE)) {
            // 1. Least-privilege delegated token for the MCP audience
            String token = credentials.delegatedToken(session, PoppyScopes.AUD_MCP, List.of(
                    PoppyScopes.MCP_TOOLS_READ, PoppyScopes.MCP_TOOLS_EXECUTE,
                    PoppyScopes.MCP_RESOURCES_READ, PoppyScopes.MCP_PROMPTS_READ));
            steps.add("token-exchange aud=" + PoppyScopes.AUD_MCP);

            // 2. Lifecycle: initialize + capability negotiation
            McpConnection connection = gateway.connect(endpoints.mcpEndpoint(), token);
            steps.add("initialize session=" + connection.sessionId());
            try (var p = TraceContext.phase(PoppyPhase.CAPABILITY_NEGOTIATION)) {
                negotiator.negotiate(session, TARGET, MuseAtlasIdentity.MCP_CONSUMABLE,
                        connection.serverCapabilities().keySet(), List.of("tools", "resources"));
            }
            steps.add("capabilities negotiated");

            // 3. Discovery
            List<McpToolDescriptor> tools = gateway.listTools(connection);
            List<String> names = tools.stream().map(McpToolDescriptor::name).toList();
            List<String> missing = REQUIRED_TOOLS.stream().filter(t -> !names.contains(t)).toList();
            if (!missing.isEmpty()) {
                throw new IllegalStateException("MCP server lacks required tools " + missing);
            }
            steps.add("tools/list (" + tools.size() + " tools)");

            // 4. Context: resources and prompt templates
            gateway.listResources(connection);
            Map<String, Object> preferences = json.readValue(
                    gateway.readResource(connection, "poppy://atlas/user/preferences"), Map.class);
            session.remember("traveler.preferences", preferences, TARGET + " resource");
            steps.add("resources/read preferences");

            String brief = gateway.getPrompt(connection, "trip-brief",
                    Map.of("city", city, "days", String.valueOf(days), "traveler", session.userGrant().name()));
            session.remember("trip.brief", brief, TARGET + " prompt");
            steps.add("prompts/get trip-brief");

            // 5. Tool execution
            Map<String, Object> weather = gateway.callTool(connection, "weather.forecast", Map.of("city", city, "month", month));
            Map<String, Object> weatherData = (Map<String, Object>) weather.get("structuredContent");
            session.remember("weather", weatherData, TARGET + " tool weather.forecast");

            Map<String, Object> events = gateway.callTool(connection, "events.search",
                    Map.of("city", city, "month", month, "category", "culture"));
            List<Map<String, Object>> eventList =
                    (List<Map<String, Object>>) ((Map<String, Object>) events.get("structuredContent")).get("events");
            session.remember("events", eventList, TARGET + " tool events.search");
            steps.add("tools/call weather.forecast, events.search");

            // 6. Tool that triggers server → client sampling
            // Slot per day: morning = interest (museums), afternoon = neighbourhood, evening = event.
            List<String> interests = (List<String>) preferences.get("interests");
            List<String> afternoons = List.of("Alfama walk & miradouros", "Belém riverside", "Baixa & Chiado cafés");
            List<String> highlights = new ArrayList<>();
            for (int d = 0; d < days; d++) {
                highlights.add(d < interests.size() ? interests.get(d) + " museums" : "free morning");
                highlights.add(afternoons.get(d % afternoons.size()));
                highlights.add(d < eventList.size() ? String.valueOf(eventList.get(d).get("title")) : "dinner & fado");
            }
            Map<String, Object> itinerary = gateway.callTool(connection, "itinerary.compose", Map.of(
                    "city", city, "days", days, "highlights", highlights,
                    "weather", "highs " + weatherData.get("avgHighC") + "°C, " + weatherData.get("rainyDays") + " rainy days"));
            String itineraryText = McpClientGateway.firstText(itinerary);
            session.remember("itinerary.draft", itineraryText, TARGET + " tool itinerary.compose (+sampling)");
            steps.add("tools/call itinerary.compose (+ sampling/createMessage callback)");

            // 7. Shutdown
            gateway.close(connection);
            steps.add("session terminated");

            long facts = session.context().values().stream().filter(e -> e.source().startsWith(TARGET)).count();
            PoppyLog.of(log, PoppyPhase.MCP_SHUTDOWN).kv("factsIngested", facts)
                    .info("MCP flow complete - {} facts ingested into session context", facts);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("weather", weatherData.get("advice"));
            data.put("events", eventList.size());
            data.put("itinerary", itineraryText);
            return new IntentOutcome(intent.id(), true, "Weather, events and itinerary gathered via MCP", steps, data);
        }
    }
}

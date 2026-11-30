package com.museatlas.poppy.simulation;

import com.museatlas.poppy.core.Channel;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class AgentToMcpScenario extends DemoScenario {

    @Override public int order() { return 1; }
    @Override public String name() { return "Agent → MCP server"; }
    @Override public Channel channel() { return Channel.MCP; }

    @Override
    protected List<String> narrative() {
        return List.of(
                "[AUTH-TOKEN-EXCHANGE] trade the user's delegation grant for an mcp://atlas-knowledge token",
                "[MCP-INITIALIZE] initialize → Mcp-Session-Id, then notifications/initialized",
                "[CAPABILITY-NEGOTIATE] intersect client/server capabilities (tools, resources required)",
                "[MCP-TOOL-DISCOVERY] tools/list",
                "[MCP-RESOURCE-READ] resources/list + resources/read user preferences",
                "[MCP-PROMPT-GET] prompts/list + prompts/get trip-brief",
                "[MCP-TOOL-EXEC] tools/call weather.forecast, events.search",
                "[MCP-SAMPLING] tools/call itinerary.compose → server calls back sampling/createMessage",
                "[MCP-SHUTDOWN] DELETE the MCP session");
    }

    @Override
    protected List<String> expectedContext() {
        return List.of("traveler.preferences", "trip.brief", "weather", "events", "itinerary.draft");
    }
}

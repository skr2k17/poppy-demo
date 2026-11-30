package com.museatlas.poppy.mcp.server;

import com.museatlas.poppy.protocol.mcp.McpToolDescriptor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tools, resources and prompts exposed by the simulated "Atlas Knowledge" MCP server.
 * Data is static and fictional so the demo is deterministic.
 */
@Component
public class McpToolCatalog {

    private final McpSamplingClient sampling;

    public McpToolCatalog(McpSamplingClient sampling) {
        this.sampling = sampling;
    }

    public List<McpToolDescriptor> tools() {
        return List.of(
                new McpToolDescriptor("weather.forecast", "Climate outlook",
                        "Monthly climate outlook for a city: temperatures, rainfall, daylight.",
                        schema(Map.of("city", "string", "month", "string"), List.of("city", "month"))),
                new McpToolDescriptor("events.search", "Cultural events",
                        "Search cultural events in a city for a month, optionally by category.",
                        schema(Map.of("city", "string", "month", "string", "category", "string"), List.of("city", "month"))),
                new McpToolDescriptor("itinerary.compose", "Itinerary composer",
                        "Compose a day-by-day itinerary. Uses client-side sampling (the agent's own model).",
                        schema(Map.of("city", "string", "days", "integer", "weather", "string",
                                "highlights", "array"), List.of("city", "days", "highlights"))));
    }

    /** @return MCP {@code CallToolResult} */
    public Map<String, Object> call(McpServerSession session, String name, Map<String, Object> args) {
        return switch (name) {
            case "weather.forecast" -> weather(args);
            case "events.search" -> events(args);
            case "itinerary.compose" -> itinerary(session, args);
            default -> throw new IllegalArgumentException("Unknown tool: " + name);
        };
    }

    private Map<String, Object> weather(Map<String, Object> args) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("city", args.get("city"));
        data.put("month", args.get("month"));
        data.put("avgHighC", 19);
        data.put("avgLowC", 11);
        data.put("rainyDays", 8);
        data.put("daylightHours", 11.8);
        data.put("advice", "Mild with passing showers - plan indoor museums for mornings, viewpoints at sunset");
        String text = "%s in %s: highs ~19°C, lows ~11°C, ~8 rainy days, 11.8h daylight. %s"
                .formatted(args.get("city"), args.get("month"), data.get("advice"));
        return result(text, data);
    }

    private Map<String, Object> events(Map<String, Object> args) {
        List<Map<String, Object>> events = List.of(
                Map.of("title", "Azulejo Night Lights (tile projections in Alfama)", "category", "art", "days", "Thu-Sat"),
                Map.of("title", "Fado in the Cloisters concert series", "category", "music", "days", "Fri"),
                Map.of("title", "Riverside Spring Design Biennale", "category", "design", "days", "daily"));
        return result("Found %d cultural events in %s during %s".formatted(events.size(), args.get("city"),
                args.get("month")), Map.of("events", events));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> itinerary(McpServerSession session, Map<String, Object> args) {
        if (!session.supportsSampling()) {
            return Map.of("isError", true,
                    "content", List.of(Map.of("type", "text", "text", "client does not support sampling")));
        }
        List<String> highlights = (List<String>) args.getOrDefault("highlights", List.of());
        StringBuilder prompt = new StringBuilder()
                .append("Compose an itinerary.\n")
                .append("City: ").append(args.get("city")).append('\n')
                .append("Days: ").append(args.get("days")).append('\n')
                .append("Weather: ").append(args.getOrDefault("weather", "unknown")).append('\n')
                .append("Highlights:\n");
        highlights.forEach(h -> prompt.append("- ").append(h).append('\n'));
        String text = sampling.createMessage(session,
                "You are a concise travel planner. Respect the traveler's pace preferences.", prompt.toString(), 400);
        return result(text, Map.of("itinerary", text, "generatedBy", "client-sampling"));
    }

    // ---------------------------------------------------------------------------------- resources

    public List<Map<String, Object>> resources() {
        return List.of(
                Map.of("uri", "poppy://atlas/user/preferences", "name", "Traveler preferences",
                        "mimeType", "application/json", "description", "Preferences of the delegating user"),
                Map.of("uri", "poppy://atlas/guides/lisbon", "name", "Lisbon quick guide", "mimeType", "text/markdown"));
    }

    public Map<String, Object> read(String uri, String subject) {
        return switch (uri) {
            case "poppy://atlas/user/preferences" -> Map.of("contents", List.of(Map.of(
                    "uri", uri, "mimeType", "application/json",
                    "text", """
                            {"subject":"%s","pace":"relaxed","interests":["azulejo tiles","maritime history","contemporary art"],\
                            "dining":{"dietary":"vegetarian-friendly","ambience":"traditional","budgetPerPersonEur":45},\
                            "preferredMuseumSlot":"10:00"}""".formatted(subject))));
            case "poppy://atlas/guides/lisbon" -> Map.of("contents", List.of(Map.of(
                    "uri", uri, "mimeType", "text/markdown",
                    "text", "# Lisbon\n- Neighbourhoods: Alfama, Baixa, Belém\n- Tip: buy a 24h transit card\n")));
            default -> throw new IllegalArgumentException("Unknown resource: " + uri);
        };
    }

    // ------------------------------------------------------------------------------------ prompts

    public List<Map<String, Object>> prompts() {
        return List.of(Map.of("name", "trip-brief", "title", "Trip brief",
                "description", "Brief the agent before planning a city trip",
                "arguments", List.of(Map.of("name", "city", "required", true),
                        Map.of("name", "days", "required", true),
                        Map.of("name", "traveler", "required", false))));
    }

    public Map<String, Object> prompt(String name, Map<String, Object> args) {
        if (!"trip-brief".equals(name)) {
            throw new IllegalArgumentException("Unknown prompt: " + name);
        }
        String text = ("Plan %s days in %s for %s. Prioritise culture, keep mornings for museums, "
                + "leave evenings for dining. Confirm bookings only with explicit delegated consent.")
                .formatted(args.get("days"), args.get("city"), args.getOrDefault("traveler", "the traveler"));
        return Map.of("description", "Trip brief for " + args.get("city"),
                "messages", List.of(Map.of("role", "user", "content", Map.of("type", "text", "text", text))));
    }

    // ------------------------------------------------------------------------------------ helpers

    private static Map<String, Object> result(String text, Map<String, Object> structured) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(Map.of("type", "text", "text", text)));
        result.put("structuredContent", structured);
        result.put("isError", false);
        return result;
    }

    private static Map<String, Object> schema(Map<String, String> props, List<String> required) {
        Map<String, Object> properties = new LinkedHashMap<>();
        props.forEach((k, v) -> properties.put(k, "array".equals(v)
                ? Map.of("type", "array", "items", Map.of("type", "string"))
                : Map.of("type", v)));
        return Map.of("type", "object", "properties", properties, "required", new ArrayList<>(required));
    }
}

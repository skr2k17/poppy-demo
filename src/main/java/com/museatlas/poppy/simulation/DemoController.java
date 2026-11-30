package com.museatlas.poppy.simulation;

import com.museatlas.poppy.core.Channel;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Re-run the simulation on demand and fetch the last report.
 *
 * <ul>
 *   <li>{@code POST /api/demo/run}: all three flows (MCP, web, A2A) in one session</li>
 *   <li>{@code POST /api/demo/run/{flow}}: one flow only, where flow is {@code mcp}, {@code web} or {@code a2a}</li>
 * </ul>
 * Both take an optional body {@code {"goal": "…"}}; without it the configured goal is used.
 */
@RestController
@RequestMapping("/api/demo")
public class DemoController {

    private static final int MAX_GOAL_LENGTH = 300;

    private final DemoSimulationRunner runner;
    private final DemoProperties properties;

    public DemoController(DemoSimulationRunner runner, DemoProperties properties) {
        this.runner = runner;
        this.properties = properties;
    }

    public record RunRequest(String goal) {
    }

    @PostMapping("/run")
    public ResponseEntity<?> run(@RequestBody(required = false) RunRequest request) {
        return start(request, EnumSet.allOf(Channel.class));
    }

    @PostMapping("/run/{flow}")
    public ResponseEntity<?> runFlow(@PathVariable String flow, @RequestBody(required = false) RunRequest request) {
        Channel channel;
        try {
            channel = Channel.valueOf(flow.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "unknown flow '" + flow + "' (use mcp, web or a2a)"));
        }
        return start(request, EnumSet.of(channel));
    }

    @GetMapping("/report")
    public ResponseEntity<DemoReport> report() {
        DemoReport report = runner.lastReport();
        return report == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(report);
    }

    private ResponseEntity<?> start(RunRequest request, Set<Channel> channels) {
        String goal = request == null || request.goal() == null ? "" : request.goal().strip();
        if (goal.length() > MAX_GOAL_LENGTH) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "goal must be at most " + MAX_GOAL_LENGTH + " characters"));
        }
        return ResponseEntity.ok(runner.run(goal.isEmpty() ? properties.userGoal() : goal, channels));
    }
}

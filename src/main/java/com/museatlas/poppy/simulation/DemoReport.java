package com.museatlas.poppy.simulation;

import java.util.List;
import java.util.Map;

public record DemoReport(String sessionId, String bootstrapTraceId, boolean success, long durationMs,
                         String finalSessionState, List<ScenarioResult> scenarios, Map<String, String> contextSources) {
}

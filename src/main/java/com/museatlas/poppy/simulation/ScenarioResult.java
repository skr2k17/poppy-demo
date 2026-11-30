package com.museatlas.poppy.simulation;

import com.museatlas.poppy.core.Channel;

import java.util.List;
import java.util.Map;

public record ScenarioResult(int order, String name, Channel channel, String traceId, boolean success,
                             long durationMs, String summary, List<String> steps, Map<String, Object> data,
                             String error, int traceEvents) {
}

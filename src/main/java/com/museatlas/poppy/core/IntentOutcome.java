package com.museatlas.poppy.core;

import java.util.List;
import java.util.Map;

/**
 * @param steps ordered protocol steps executed (for the demo report)
 * @param data  key results, also written to the session context
 */
public record IntentOutcome(String intentId, boolean success, String summary, List<String> steps,
                            Map<String, Object> data) {
}

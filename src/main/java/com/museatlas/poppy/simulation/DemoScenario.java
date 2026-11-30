package com.museatlas.poppy.simulation;

import com.museatlas.poppy.core.AgentIntent;
import com.museatlas.poppy.core.AgentSession;
import com.museatlas.poppy.core.Channel;
import com.museatlas.poppy.core.IntentOutcome;
import com.museatlas.poppy.core.MuseAtlasAgent;
import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Base class for the demo scenarios: prints a narrated banner, dispatches the planned intent through
 * the Muse Atlas core and verifies that the expected facts landed in the session context.
 */
public abstract class DemoScenario {

    private static final Logger log = LoggerFactory.getLogger(DemoScenario.class);

    public abstract int order();

    public abstract String name();

    public abstract Channel channel();

    /** What the trace will show, step by step. */
    protected abstract List<String> narrative();

    /** Context keys that must exist after a successful run. */
    protected abstract List<String> expectedContext();

    public ScenarioResult run(MuseAtlasAgent agent, AgentSession session, AgentIntent intent) {
        String traceId = TraceContext.traceId();
        banner(traceId);
        long start = System.currentTimeMillis();
        try {
            IntentOutcome outcome = agent.dispatch(session, intent);
            List<String> missing = expectedContext().stream().filter(k -> session.recall(k) == null).toList();
            if (!missing.isEmpty()) {
                throw new IllegalStateException("expected context missing: " + missing);
            }
            long duration = System.currentTimeMillis() - start;
            PoppyLog.of(log, PoppyPhase.DEMO).kv("scenario", name()).kv("durationMs", duration).kv("result", "PASS")
                    .info("✔ Scenario {} '{}' PASSED in {} ms - {}", order(), name(), duration, outcome.summary());
            outcome.data().forEach((k, v) -> PoppyLog.of(log, PoppyPhase.DEMO).info("    {} = {}", k, v));
            return new ScenarioResult(order(), name(), channel(), traceId, true, duration, outcome.summary(),
                    outcome.steps(), outcome.data(), null, 0);
        } catch (RuntimeException e) {
            long duration = System.currentTimeMillis() - start;
            PoppyLog.of(log, PoppyPhase.DEMO).kv("scenario", name()).kv("result", "FAIL").cause(e)
                    .error("✘ Scenario {} '{}' FAILED after {} ms: {}", order(), name(), duration, e.getMessage());
            return new ScenarioResult(order(), name(), channel(), traceId, false, duration, null, List.of(),
                    java.util.Map.of(), e.getClass().getSimpleName() + ": " + e.getMessage(), 0);
        }
    }

    private void banner(String traceId) {
        PoppyLog.of(log, PoppyPhase.DEMO).info("══════════════════════════════════════════════════════════════════════");
        PoppyLog.of(log, PoppyPhase.DEMO).kv("scenario", name()).kv("channel", channel())
                .info("▶ SCENARIO {} · {} · channel={} · traceId={}", order(), name(), channel(), traceId);
        List<String> steps = narrative();
        for (int i = 0; i < steps.size(); i++) {
            PoppyLog.of(log, PoppyPhase.DEMO).info("   {}. {}", i + 1, steps.get(i));
        }
        PoppyLog.of(log, PoppyPhase.DEMO).info("══════════════════════════════════════════════════════════════════════");
    }
}

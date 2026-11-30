package com.museatlas.poppy.simulation;

import com.museatlas.poppy.core.AgentIntent;
import com.museatlas.poppy.core.AgentSession;
import com.museatlas.poppy.core.MuseAtlasAgent;
import com.museatlas.poppy.core.MuseAtlasIdentity;
import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.observability.TraceRecorder;
import com.museatlas.poppy.transport.PoppyEndpoints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.museatlas.poppy.core.Channel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Executes the three POPPY flows sequentially, in one Muse Atlas session:
 * bootstrap (OIDC login + planning) → Agent→MCP → Agent→Website → Agent→Agent.
 * Each scenario runs under its own traceId; all share the sessionId.
 */
@Component
public class DemoSimulationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoSimulationRunner.class);

    private final MuseAtlasAgent agent;
    private final List<DemoScenario> scenarios;
    private final DemoProperties properties;
    private final TraceRecorder recorder;
    private final PoppyEndpoints endpoints;
    private final ApplicationContext context;
    private volatile DemoReport lastReport;

    public DemoSimulationRunner(MuseAtlasAgent agent, List<DemoScenario> scenarios, DemoProperties properties,
                                TraceRecorder recorder, PoppyEndpoints endpoints, ApplicationContext context) {
        this.agent = agent;
        this.scenarios = scenarios.stream().sorted(Comparator.comparingInt(DemoScenario::order)).toList();
        this.properties = properties;
        this.recorder = recorder;
        this.endpoints = endpoints;
        this.context = context;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!properties.autoRun()) {
            log.info("[DEMO] auto-run disabled - open the simulator at {}/ or trigger with: curl -X POST {}/api/demo/run",
                    endpoints.baseUrl(), endpoints.baseUrl());
            return;
        }
        DemoReport report = runAll();
        if (!properties.exitAfterRun()) {
            log.info("[DEMO] Visual simulator: open {}/ in a browser", endpoints.baseUrl());
        }
        if (properties.exitAfterRun()) {
            int code = report.success() ? 0 : 1;
            System.exit(SpringApplication.exit(context, () -> code));
        }
    }

    public DemoReport lastReport() {
        return lastReport;
    }

    public DemoReport runAll() {
        return runAll(properties.userGoal());
    }

    /** Runs every scenario in a new session for the given user goal. */
    public DemoReport runAll(String userGoal) {
        return run(userGoal, EnumSet.allOf(Channel.class));
    }

    /**
     * Runs only the scenarios for the given channels (in their usual order) in a new session. Login and
     * planning always run first. A flow run on its own simply lacks facts an earlier flow would have added,
     * and its handler falls back (for example A2A books dinner on the planned date instead of the ticket date).
     */
    public synchronized DemoReport run(String userGoal, Set<Channel> channels) {
        long start = System.currentTimeMillis();
        String bootstrapTrace = TraceContext.newTraceId();
        List<ScenarioResult> results = new ArrayList<>();
        List<DemoScenario> selected = scenarios.stream().filter(s -> channels.contains(s.channel())).toList();
        AgentSession session;
        List<AgentIntent> plan;

        try (var t = TraceContext.begin(bootstrapTrace, null);
             var r = TraceContext.route("demo-runner", MuseAtlasIdentity.SHORT_NAME, PoppyPhase.DEMO)) {
            header(userGoal, selected);
            session = agent.openSession(userGoal);
        }
        session.addTrace(bootstrapTrace);

        try (var t = TraceContext.begin(bootstrapTrace, session.id());
             var r = TraceContext.route(MuseAtlasIdentity.SHORT_NAME, MuseAtlasIdentity.SHORT_NAME, PoppyPhase.DEMO)) {
            PoppyLog.of(log, PoppyPhase.DEMO).info("▶ BOOTSTRAP · user authentication (OIDC + PKCE) and planning · traceId={}",
                    bootstrapTrace);
            agent.authenticate(session);
            plan = agent.plan(session);
        } catch (RuntimeException e) {
            PoppyLog.of(log, PoppyPhase.DEMO).cause(e).error("Bootstrap failed: {}", e.getMessage());
            return finish(session, bootstrapTrace, results, selected.size(), start);
        }

        for (DemoScenario scenario : selected) {
            AgentIntent intent = plan.stream().filter(i -> i.channel() == scenario.channel()).findFirst().orElseThrow();
            String traceId = TraceContext.newTraceId();
            session.addTrace(traceId);
            try (var t = TraceContext.begin(traceId, session.id());
                 var r = TraceContext.route(MuseAtlasIdentity.SHORT_NAME, MuseAtlasIdentity.SHORT_NAME, PoppyPhase.DEMO)) {
                results.add(scenario.run(agent, session, intent));
            }
        }
        return finish(session, bootstrapTrace, results, selected.size(), start);
    }

    private DemoReport finish(AgentSession session, String bootstrapTrace, List<ScenarioResult> results,
                              int expected, long start) {
        boolean success = results.size() == expected && results.stream().allMatch(ScenarioResult::success);
        List<ScenarioResult> counted = results.stream().map(r -> new ScenarioResult(r.order(), r.name(), r.channel(),
                r.traceId(), r.success(), r.durationMs(), r.summary(), r.steps(), r.data(), r.error(),
                recorder.events(r.traceId()).size())).toList();
        Map<String, String> sources = new LinkedHashMap<>();
        session.context().forEach((k, v) -> sources.put(k, v.source()));

        try (var t = TraceContext.begin(bootstrapTrace, session.id());
             var r = TraceContext.route(MuseAtlasIdentity.SHORT_NAME, MuseAtlasIdentity.SHORT_NAME, PoppyPhase.DEMO)) {
            agent.complete(session, success, success ? "all scenarios completed" : "one or more scenarios failed");
            DemoReport report = new DemoReport(session.id(), bootstrapTrace, success, System.currentTimeMillis() - start,
                    session.state().name(), counted, sources);
            summary(report);
            lastReport = report;
            return report;
        }
    }

    private void header(String userGoal, List<DemoScenario> selected) {
        line("╔════════════════════════════════════════════════════════════════════════╗");
        line("║  MUSE ATLAS · POPPY 1.0 (Personal Agent Protocol) end-to-end simulation ║");
        line("╚════════════════════════════════════════════════════════════════════════╝");
        line("User goal : \"" + userGoal + "\"");
        if (selected.size() < scenarios.size()) {
            line("Flows     : " + selected.stream().map(s -> s.channel().name()).toList() + " only");
        }
        line("Systems   : muse-atlas · poppy-idp · atlas-knowledge-mcp · lisbon-museums.example · orion-concierge");
        line("Endpoint  : " + endpoints.baseUrl() + "   JSON trace log: logs/poppy-trace.jsonl");
    }

    private void summary(DemoReport report) {
        line("╔════════════════════════════════════════════════════════════════════════╗");
        line("║                        POPPY SIMULATION REPORT                         ║");
        line("╚════════════════════════════════════════════════════════════════════════╝");
        line("Session " + report.sessionId() + " → " + report.finalSessionState() + " in " + report.durationMs()
                + " ms   (bootstrap trace " + report.bootstrapTraceId() + ")");
        for (ScenarioResult r : report.scenarios()) {
            line("%s %d. %-22s %-4s %5d ms  %3d trace events  traceId=%s".formatted(r.success() ? "✔" : "✘",
                    r.order(), r.name(), r.channel(), r.durationMs(), r.traceEvents(), r.traceId()));
            if (r.success()) {
                r.data().forEach((k, v) -> line("      · %s: %s".formatted(k, abbreviate(String.valueOf(v)))));
            } else {
                line("      · error: " + r.error());
            }
        }
        line("Context memory provenance:");
        report.contextSources().forEach((k, v) -> line("      · %-22s ← %s".formatted(k, v)));
        line("Inspect traces:");
        line("      curl -s " + endpoints.url("/api/traces") + " | jq");
        if (!report.scenarios().isEmpty()) {
            String id = report.scenarios().getLast().traceId();
            line("      curl -s " + endpoints.url("/api/traces/" + id) + " | jq '.[] | [.phase, .sourceAgent, .targetSystem, .message]'");
            line("      jq -c 'select(.traceId==\"" + id + "\") | {phase: .poppyProtocolPhase, msg: .message}' logs/poppy-trace.jsonl");
        }
        line("      curl -s " + endpoints.url("/api/sessions/" + report.sessionId()) + " | jq");
        line(report.success() ? "RESULT: ALL SCENARIOS PASSED ✔" : "RESULT: FAILURES DETECTED ✘");
    }

    private static String abbreviate(String s) {
        return s.length() > 110 ? s.substring(0, 107) + "..." : s;
    }

    private static void line(String text) {
        PoppyLog.of(log, PoppyPhase.DEMO).info("{}", text);
    }
}

package com.museatlas.poppy;

import com.museatlas.poppy.core.SessionManager;
import com.museatlas.poppy.core.SessionState;
import com.museatlas.poppy.observability.TraceRecorder;
import com.museatlas.poppy.simulation.DemoReport;
import com.museatlas.poppy.simulation.DemoSimulationRunner;
import com.museatlas.poppy.simulation.ScenarioResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "poppy.demo.auto-run=false")
class EndToEndSimulationTest {

    @Autowired DemoSimulationRunner runner;
    @Autowired TraceRecorder recorder;
    @Autowired SessionManager sessions;

    @Test
    void allThreeScenariosPassAndEveryTraceEventCarriesPoppyAttributes() {
        DemoReport report = runner.runAll();

        assertThat(report.success()).as("demo report %s", report).isTrue();
        assertThat(report.scenarios()).extracting(ScenarioResult::name)
                .containsExactly("Agent → MCP server", "Agent → Website", "Agent → Agent (A2A)");
        assertThat(sessions.find(report.sessionId()).orElseThrow().state()).isEqualTo(SessionState.COMPLETED);

        for (ScenarioResult scenario : report.scenarios()) {
            List<TraceRecorder.TraceEvent> events = recorder.events(scenario.traceId());
            assertThat(events).isNotEmpty();
            assertThat(events).allSatisfy(e -> {
                assertThat(e.traceId()).isEqualTo(scenario.traceId());
                assertThat(e.sessionId()).isEqualTo(report.sessionId());
                assertThat(e.sourceAgent()).isNotBlank();
                assertThat(e.targetSystem()).isNotBlank();
                assertThat(e.phase()).isNotBlank();
                assertThat(e.message()).startsWith("[");
            });
        }

        assertThat(phases(report.scenarios().get(0))).contains("MCP_INITIALIZE", "MCP_TOOL_DISCOVERY",
                "MCP_RESOURCE_READ", "MCP_PROMPT_GET", "MCP_TOOL_EXEC", "MCP_SAMPLING", "MCP_SHUTDOWN",
                "AUTH_TOKEN_EXCHANGE", "AUTH_TOKEN_VERIFY", "CAPABILITY_NEGOTIATION");
        assertThat(phases(report.scenarios().get(1))).contains("WEB_POLICY_CHECK", "WEB_BROWSE_FETCH",
                "WEB_DOM_EXTRACT", "WEB_NAVIGATE", "WEB_INTERACT", "WEB_METADATA_INGEST");
        assertThat(phases(report.scenarios().get(2))).contains("A2A_DISCOVERY", "A2A_HANDSHAKE",
                "A2A_TASK_DELEGATE", "A2A_TASK_STATUS", "A2A_TASK_RESULT", "A2A_CLOSE", "SESSION_STATE");

        // Facts gathered by MCP and web flow into the A2A delegation
        assertThat(report.scenarios().get(1).data().get("museum")).isEqualTo("Museu do Azulejo Atlântico");
        assertThat(report.scenarios().get(2).data().get("restaurant")).isEqualTo("Taberna da Luz");
    }

    private Set<String> phases(ScenarioResult scenario) {
        return recorder.events(scenario.traceId()).stream().map(TraceRecorder.TraceEvent::phase)
                .collect(Collectors.toSet());
    }
}

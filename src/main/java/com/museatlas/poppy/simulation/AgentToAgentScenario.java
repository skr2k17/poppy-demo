package com.museatlas.poppy.simulation;

import com.museatlas.poppy.core.Channel;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class AgentToAgentScenario extends DemoScenario {

    @Override public int order() { return 3; }
    @Override public String name() { return "Agent → Agent (A2A)"; }
    @Override public Channel channel() { return Channel.A2A; }

    @Override
    protected List<String> narrative() {
        return List.of(
                "[A2A-DISCOVERY] fetch Orion Concierge's /.well-known/poppy-agent-card.json",
                "[CAPABILITY-NEGOTIATE] agree on delegation + secure messaging suite",
                "[AUTH-TOKEN-EXCHANGE] delegated token for agent://orion-concierge (act = muse-atlas)",
                "[A2A-HANDSHAKE] HELLO/WELCOME, X25519 + HKDF key agreement, key confirmation",
                "[A2A-TASK-DELEGATE] sealed TASK_DELEGATE (dining.reserve) built from MCP + web context",
                "[A2A-TASK-STATUS] poll SUBMITTED → WORKING → COMPLETED over the sealed channel",
                "[A2A-TASK-RESULT] ingest the reservation artifact",
                "[A2A-CLOSE] close the channel and discard keys");
    }

    @Override
    protected List<String> expectedContext() {
        return List.of("dining.reservation");
    }
}

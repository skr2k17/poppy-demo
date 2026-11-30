package com.museatlas.poppy.simulation;

import com.museatlas.poppy.core.Channel;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class AgentToWebsiteScenario extends DemoScenario {

    @Override public int order() { return 2; }
    @Override public String name() { return "Agent → Website"; }
    @Override public Channel channel() { return Channel.WEB; }

    @Override
    protected List<String> narrative() {
        return List.of(
                "[AUTH-TOKEN-EXCHANGE] obtain a token for audience https://lisbon-museums.example",
                "[WEB-POLICY-CHECK] read /.well-known/poppy-agent.json + robots.txt",
                "[CAPABILITY-NEGOTIATE] match site features (JSON-LD, agent forms, bearer auth)",
                "[WEB-BROWSE-FETCH]/[WEB-DOM-EXTRACT] home page; disallowed & off-site links are skipped",
                "[WEB-NAVIGATE] visit each museum page, extract schema.org/Museum",
                "[WEB-METADATA-INGEST] rank by aggregateRating and store in session context",
                "[WEB-INTERACT] fill data-poppy-action=reserve-ticket form and submit with bearer token",
                "[WEB-METADATA-INGEST] ingest schema.org/Reservation from the confirmation page");
    }

    @Override
    protected List<String> expectedContext() {
        return List.of("museum.candidates", "museum.selected", "museum.ticket");
    }
}

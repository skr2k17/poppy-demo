package com.museatlas.poppy;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Muse Atlas - POPPY 1.0 reference demo.
 *
 * <p>A single Spring Boot process hosts five logical systems so the complete protocol flow can be
 * observed in one log stream:
 * <ul>
 *   <li><b>muse-atlas</b> - the primary personal agent (core orchestrator + protocol clients)</li>
 *   <li><b>poppy-idp</b> - OAuth 2.0 / OIDC identity provider with RFC 8693 token exchange</li>
 *   <li><b>atlas-knowledge-mcp</b> - an MCP server (JSON-RPC 2.0 over Streamable-HTTP style transport)</li>
 *   <li><b>lisbon-museums.example</b> - a POPPY-aware website</li>
 *   <li><b>orion-concierge</b> - an external peer agent speaking POPPY A2A</li>
 * </ul>
 * All traffic between them goes over real loopback HTTP with bearer tokens, so every hop is traced.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class PoppyDemoApplication {

    public static void main(String[] args) {
        SpringApplication.run(PoppyDemoApplication.class, args);
    }
}

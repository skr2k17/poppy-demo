package com.museatlas.poppy.core;

import com.museatlas.poppy.protocol.AgentRef;

import java.util.List;

/** Static identity and advertised capabilities of the Muse Atlas agent. */
public final class MuseAtlasIdentity {

    public static final String CLIENT_ID = "muse-atlas";
    public static final String SHORT_NAME = "muse-atlas";
    public static final AgentRef REF = new AgentRef("agent://muse-atlas", "Muse Atlas", null);
    public static final String USER_AGENT = "MuseAtlas/1.0 (+POPPY/1.0; agent://muse-atlas)";

    /** Capabilities Muse Atlas offers when negotiating with MCP servers (MCP client capability names). */
    public static final List<String> MCP_CLIENT_CAPABILITIES = List.of("sampling", "roots");
    /** Server capabilities Muse Atlas can consume. */
    public static final List<String> MCP_CONSUMABLE = List.of("tools", "resources", "prompts", "logging");

    /** Web-agent features Muse Atlas supports. */
    public static final List<String> WEB_FEATURES =
            List.of("structured-data:json-ld", "open-graph", "agent-forms", "poppy-intent-header", "bearer-auth");

    /** A2A capabilities Muse Atlas offers. */
    public static final List<String> A2A_CAPABILITIES =
            List.of("task.delegation", "task.status-polling", "secure-messaging.x25519-a256gcm", "context.sharing");

    private MuseAtlasIdentity() {
    }
}

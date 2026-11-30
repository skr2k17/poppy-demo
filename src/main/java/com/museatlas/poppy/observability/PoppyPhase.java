package com.museatlas.poppy.observability;

/**
 * POPPY 1.0 protocol phases. The enum name is written to the {@code poppyProtocolPhase} MDC key;
 * the {@link #tag()} is the human-readable flow indicator that prefixes every log message.
 */
public enum PoppyPhase {

    // --- Session / orchestration -------------------------------------------------------------
    SESSION_STATE("SESSION-STATE", Domain.CORE),
    AGENT_PLAN("AGENT-PLAN", Domain.CORE),
    INTENT_ROUTING("AGENT-ROUTER", Domain.CORE),
    CAPABILITY_NEGOTIATION("CAPABILITY-NEGOTIATE", Domain.CORE),

    // --- Identity & authorization (OAuth 2.0 / OIDC extensions) -----------------------------
    AUTH_AUTHORIZE("AUTH-AUTHORIZE", Domain.AUTH),
    AUTH_TOKEN_ISSUE("AUTH-TOKEN-ISSUE", Domain.AUTH),
    AUTH_TOKEN_EXCHANGE("AUTH-TOKEN-EXCHANGE", Domain.AUTH),
    AUTH_TOKEN_VERIFY("AUTH-TOKEN-VERIFY", Domain.AUTH),

    // --- Agent <-> MCP ------------------------------------------------------------------------
    MCP_INITIALIZE("MCP-INITIALIZE", Domain.MCP),
    MCP_TOOL_DISCOVERY("MCP-TOOL-DISCOVERY", Domain.MCP),
    MCP_RESOURCE_READ("MCP-RESOURCE-READ", Domain.MCP),
    MCP_PROMPT_GET("MCP-PROMPT-GET", Domain.MCP),
    MCP_TOOL_EXEC("MCP-TOOL-EXEC", Domain.MCP),
    MCP_SAMPLING("MCP-SAMPLING", Domain.MCP),
    MCP_SHUTDOWN("MCP-SHUTDOWN", Domain.MCP),

    // --- Agent <-> Website --------------------------------------------------------------------
    WEB_POLICY_CHECK("WEB-POLICY-CHECK", Domain.WEB),
    WEB_BROWSE_FETCH("WEB-BROWSE-FETCH", Domain.WEB),
    WEB_DOM_EXTRACT("WEB-DOM-EXTRACT", Domain.WEB),
    WEB_NAVIGATE("WEB-NAVIGATE", Domain.WEB),
    WEB_INTERACT("WEB-INTERACT", Domain.WEB),
    WEB_METADATA_INGEST("WEB-METADATA-INGEST", Domain.WEB),

    // --- Agent <-> Agent ----------------------------------------------------------------------
    A2A_DISCOVERY("A2A-DISCOVERY", Domain.A2A),
    A2A_HANDSHAKE("A2A-HANDSHAKE", Domain.A2A),
    A2A_SECURE_MESSAGE("A2A-SECURE-MSG", Domain.A2A),
    A2A_TASK_DELEGATE("A2A-TASK-DELEGATE", Domain.A2A),
    A2A_TASK_STATUS("A2A-TASK-STATUS", Domain.A2A),
    A2A_TASK_RESULT("A2A-TASK-RESULT", Domain.A2A),
    A2A_CLOSE("A2A-CLOSE", Domain.A2A),

    // --- Demo harness ---------------------------------------------------------------------------
    DEMO("DEMO", Domain.CORE);

    public enum Domain { CORE, AUTH, MCP, WEB, A2A }

    private final String tag;
    private final Domain domain;

    PoppyPhase(String tag, Domain domain) {
        this.tag = tag;
        this.domain = domain;
    }

    /** Visual flow indicator, e.g. {@code MCP-TOOL-EXEC}. */
    public String tag() {
        return tag;
    }

    public Domain domain() {
        return domain;
    }

    public static PoppyPhase parseOrDefault(String value, PoppyPhase fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return PoppyPhase.valueOf(value);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }
}

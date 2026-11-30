package com.museatlas.poppy.security;

/** OAuth scopes and audiences defined for the POPPY 1.0 demo topology. */
public final class PoppyScopes {

    // Delegation
    public static final String DELEGATE = "poppy:delegate";
    public static final String AGENT = "poppy:agent";

    // MCP
    public static final String MCP_TOOLS_READ = "mcp:tools.read";
    public static final String MCP_TOOLS_EXECUTE = "mcp:tools.execute";
    public static final String MCP_RESOURCES_READ = "mcp:resources.read";
    public static final String MCP_PROMPTS_READ = "mcp:prompts.read";
    public static final String MCP_SAMPLING_CALLBACK = "mcp:sampling.callback";

    // Web
    public static final String WEB_BROWSE = "web:browse";
    public static final String WEB_INTERACT = "web:interact";

    // A2A
    public static final String A2A_DISCOVER = "a2a:discover";
    public static final String A2A_HANDSHAKE = "a2a:handshake";
    public static final String A2A_MESSAGE = "a2a:message";
    public static final String A2A_DELEGATE = "a2a:delegate";

    // Audiences (resource indicators)
    public static final String AUD_MUSE_ATLAS = "agent://muse-atlas";
    public static final String AUD_MCP = "mcp://atlas-knowledge";
    public static final String AUD_WEBSITE = "https://lisbon-museums.example";
    public static final String AUD_ORION = "agent://orion-concierge";

    // RFC 8693
    public static final String GRANT_TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange";
    public static final String TOKEN_TYPE_ACCESS = "urn:ietf:params:oauth:token-type:access_token";

    private PoppyScopes() {
    }
}

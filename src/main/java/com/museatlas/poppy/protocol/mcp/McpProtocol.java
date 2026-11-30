package com.museatlas.poppy.protocol.mcp;

/** MCP constants used by both the Muse Atlas MCP client gateway and the simulated MCP server. */
public final class McpProtocol {

    public static final String PROTOCOL_VERSION = "2025-06-18";

    public static final String INITIALIZE = "initialize";
    public static final String NOTIFICATION_INITIALIZED = "notifications/initialized";
    public static final String PING = "ping";
    public static final String TOOLS_LIST = "tools/list";
    public static final String TOOLS_CALL = "tools/call";
    public static final String RESOURCES_LIST = "resources/list";
    public static final String RESOURCES_READ = "resources/read";
    public static final String PROMPTS_LIST = "prompts/list";
    public static final String PROMPTS_GET = "prompts/get";
    public static final String SAMPLING_CREATE_MESSAGE = "sampling/createMessage";

    /** POPPY experimental capability advertising the client's sampling callback endpoint. */
    public static final String POPPY_SAMPLING_CALLBACK_CAPABILITY = "poppy/sampling-callback";

    private McpProtocol() {
    }
}

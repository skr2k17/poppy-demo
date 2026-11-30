package com.museatlas.poppy.protocol;

/**
 * HTTP headers defined by the POPPY 1.0 transport binding.
 * Trace propagation reuses W3C {@code traceparent}; everything else is namespaced {@code Poppy-*}.
 */
public final class PoppyHeaders {

    public static final String TRACEPARENT = "traceparent";
    public static final String TRACE_ID = "Poppy-Trace-Id";
    public static final String VERSION = "Poppy-Version";
    public static final String SESSION_ID = "Poppy-Session-Id";
    public static final String SOURCE_AGENT = "Poppy-Source-Agent";
    public static final String PHASE = "Poppy-Phase";
    /** Declared purpose of a web request (POPPY web-agent binding). */
    public static final String INTENT = "Poppy-Intent";
    /** Agent identity advertised to websites, independent of the bearer token. */
    public static final String AGENT_ID = "Poppy-Agent-Id";

    /** MCP Streamable HTTP transport headers. */
    public static final String MCP_SESSION_ID = "Mcp-Session-Id";
    public static final String MCP_PROTOCOL_VERSION = "MCP-Protocol-Version";

    /** Id of one HTTP exchange, so both sides' log lines can be tied to the recorded wire messages. */
    public static final String EXCHANGE_ID = "Poppy-Exchange-Id";

    public static final String POPPY_VERSION = "1.0";

    private PoppyHeaders() {
    }

    public static String traceparent(String traceId, String spanId) {
        return "00-" + traceId + "-" + spanId + "-01";
    }

    /** Extracts the trace id from a W3C traceparent header ({@code 00-<trace>-<span>-<flags>}). */
    public static String traceIdFromTraceparent(String traceparent) {
        if (traceparent == null) {
            return null;
        }
        String[] parts = traceparent.split("-");
        if (parts.length != 4 || parts[1].length() != 32) {
            return null;
        }
        return parts[1];
    }
}

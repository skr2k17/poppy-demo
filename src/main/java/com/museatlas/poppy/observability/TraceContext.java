package com.museatlas.poppy.observability;

import org.slf4j.MDC;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Manages the five POPPY traceability attributes in the SLF4J MDC.
 *
 * <p>All mutators return a {@link Scope}; closing it restores the previous values, so nested
 * scopes (e.g. an MCP server calling back into the agent mid-request) unwind correctly:
 * <pre>{@code
 * try (var hop = TraceContext.route("muse-atlas", "atlas-knowledge-mcp", PoppyPhase.MCP_TOOL_EXEC)) {
 *     ...
 * }
 * }</pre>
 */
public final class TraceContext {

    public static final String TRACE_ID = "traceId";
    public static final String SESSION_ID = "sessionId";
    public static final String SOURCE_AGENT = "sourceAgent";
    public static final String TARGET_SYSTEM = "targetSystem";
    public static final String PHASE = "poppyProtocolPhase";
    /** The HTTP exchange in flight (see {@link HttpExchangeRecorder}); absent between calls. */
    public static final String EXCHANGE_ID = "exchangeId";

    private static final SecureRandom RANDOM = new SecureRandom();

    public static String exchangeId() {
        return MDC.get(EXCHANGE_ID);
    }
    private static final HexFormat HEX = HexFormat.of();

    private TraceContext() {
    }

    /** W3C trace-context compatible 128-bit trace id (32 lowercase hex chars). */
    public static String newTraceId() {
        return randomHex(16);
    }

    /** W3C trace-context compatible 64-bit span id (16 lowercase hex chars). */
    public static String newSpanId() {
        return randomHex(8);
    }

    public static Scope begin(String traceId, String sessionId) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(TRACE_ID, traceId);
        values.put(SESSION_ID, sessionId);
        return put(values);
    }

    public static Scope route(String sourceAgent, String targetSystem, PoppyPhase phase) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(SOURCE_AGENT, sourceAgent);
        values.put(TARGET_SYSTEM, targetSystem);
        values.put(PHASE, phase == null ? null : phase.name());
        return put(values);
    }

    public static Scope phase(PoppyPhase phase) {
        Map<String, String> values = new HashMap<>();
        values.put(PHASE, phase.name());
        return put(values);
    }

    public static Scope put(Map<String, String> values) {
        Map<String, String> previous = new HashMap<>();
        values.forEach((key, value) -> {
            previous.put(key, MDC.get(key));
            if (value == null) {
                MDC.remove(key);
            } else {
                MDC.put(key, value);
            }
        });
        return new Scope(previous);
    }

    public static String traceId() {
        return MDC.get(TRACE_ID);
    }

    public static String sessionId() {
        return MDC.get(SESSION_ID);
    }

    public static String sourceAgent() {
        return MDC.get(SOURCE_AGENT);
    }

    public static PoppyPhase currentPhase(PoppyPhase fallback) {
        return PoppyPhase.parseOrDefault(MDC.get(PHASE), fallback);
    }

    /** Wraps a task so it runs with the caller's MDC (for async hand-offs). */
    public static Runnable propagating(Runnable task) {
        Map<String, String> captured = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> before = MDC.getCopyOfContextMap();
            if (captured != null) {
                MDC.setContextMap(captured);
            }
            try {
                task.run();
            } finally {
                if (before == null) {
                    MDC.clear();
                } else {
                    MDC.setContextMap(before);
                }
            }
        };
    }

    private static String randomHex(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return HEX.formatHex(buffer);
    }

    /** Restores the MDC values that were present before the scope was opened. */
    public static final class Scope implements AutoCloseable {
        private final Map<String, String> previous;

        private Scope(Map<String, String> previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            previous.forEach((key, value) -> {
                if (value == null) {
                    MDC.remove(key);
                } else {
                    MDC.put(key, value);
                }
            });
        }
    }
}

package com.museatlas.poppy.observability;

import org.slf4j.Logger;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tagged, structured protocol logging.
 *
 * <p>Every message is prefixed with its visual flow indicator (e.g. {@code [MCP-TOOL-EXEC]}),
 * the {@code poppyProtocolPhase} MDC key is set for the duration of the log call, and optional
 * key/value attributes are attached through the SLF4J 2 fluent API so they appear as first-class
 * fields in the JSON log:
 * <pre>{@code
 * PoppyLog.of(log, PoppyPhase.MCP_TOOL_EXEC)
 *         .kv("tool", "weather.forecast")
 *         .info("→ tools/call {} with {}", name, args);
 * }</pre>
 */
public final class PoppyLog {

    private PoppyLog() {
    }

    public static Event of(Logger logger, PoppyPhase phase) {
        return new Event(logger, phase);
    }

    public static final class Event {
        private final Logger logger;
        private final PoppyPhase phase;
        private final Map<String, Object> attributes = new LinkedHashMap<>();
        private Throwable cause;

        private Event(Logger logger, PoppyPhase phase) {
            this.logger = logger;
            this.phase = phase;
        }

        public Event kv(String key, Object value) {
            if (value != null) {
                attributes.put(key, value);
            }
            return this;
        }

        public Event cause(Throwable throwable) {
            this.cause = throwable;
            return this;
        }

        public void info(String message, Object... args) {
            emit(Level.INFO, message, args);
        }

        public void warn(String message, Object... args) {
            emit(Level.WARN, message, args);
        }

        public void error(String message, Object... args) {
            emit(Level.ERROR, message, args);
        }

        public void debug(String message, Object... args) {
            emit(Level.DEBUG, message, args);
        }

        private void emit(Level level, String message, Object[] args) {
            String previousPhase = MDC.get(TraceContext.PHASE);
            MDC.put(TraceContext.PHASE, phase.name());
            try {
                LoggingEventBuilder builder = logger.atLevel(level).setMessage("[" + phase.tag() + "] " + message);
                for (Object arg : args) {
                    builder = builder.addArgument(arg);
                }
                for (Map.Entry<String, Object> entry : attributes.entrySet()) {
                    builder = builder.addKeyValue(entry.getKey(), entry.getValue());
                }
                if (cause != null) {
                    builder = builder.setCause(cause);
                }
                builder.log();
            } finally {
                if (previousPhase == null) {
                    MDC.remove(TraceContext.PHASE);
                } else {
                    MDC.put(TraceContext.PHASE, previousPhase);
                }
            }
        }
    }
}

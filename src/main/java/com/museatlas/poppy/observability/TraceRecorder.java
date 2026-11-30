package com.museatlas.poppy.observability;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Captures every log event that carries a {@code traceId} into an in-memory timeline, so traces
 * can be inspected over HTTP ({@code GET /api/traces/{traceId}}) without a log pipeline.
 *
 * <p>It is attached as an extra Logback appender, i.e. it sees exactly what the console and JSON
 * file see - there is no second, divergent instrumentation path.
 */
@Component
public class TraceRecorder {

    private static final int MAX_TRACES = 200;
    private static final String APPENDER_NAME = "POPPY_TRACE_RECORDER";

    private final Map<String, List<TraceEvent>> traces = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<TraceEvent>> eldest) {
                    return size() > MAX_TRACES;
                }
            });

    private AppenderBase<ILoggingEvent> appender;

    @PostConstruct
    void attach() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                record(event);
            }
        };
        appender.setName(APPENDER_NAME);
        appender.setContext(context);
        appender.start();
        context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(appender);
    }

    @PreDestroy
    void detach() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.getLogger(Logger.ROOT_LOGGER_NAME).detachAppender(APPENDER_NAME);
        appender.stop();
    }

    private void record(ILoggingEvent event) {
        Map<String, String> mdc = event.getMDCPropertyMap();
        String traceId = mdc.get(TraceContext.TRACE_ID);
        if (traceId == null) {
            return;
        }
        Map<String, Object> attributes = new LinkedHashMap<>();
        List<KeyValuePair> pairs = event.getKeyValuePairs();
        if (pairs != null) {
            for (KeyValuePair pair : pairs) {
                attributes.put(pair.key, pair.value == null ? null : String.valueOf(pair.value));
            }
        }
        TraceEvent traceEvent = new TraceEvent(
                Instant.ofEpochMilli(event.getTimeStamp()),
                event.getLevel().toString(),
                event.getLoggerName(),
                event.getThreadName(),
                traceId,
                mdc.get(TraceContext.SESSION_ID),
                mdc.get(TraceContext.SOURCE_AGENT),
                mdc.get(TraceContext.TARGET_SYSTEM),
                mdc.get(TraceContext.PHASE),
                event.getFormattedMessage(),
                attributes,
                mdc.get(TraceContext.EXCHANGE_ID));
        traces.computeIfAbsent(traceId, id -> Collections.synchronizedList(new ArrayList<>())).add(traceEvent);
    }

    public List<TraceEvent> events(String traceId) {
        List<TraceEvent> events = traces.get(traceId);
        if (events == null) {
            return List.of();
        }
        synchronized (events) {
            return List.copyOf(events);
        }
    }

    public List<TraceSummary> summaries() {
        List<TraceSummary> result = new ArrayList<>();
        synchronized (traces) {
            traces.forEach((traceId, events) -> {
                synchronized (events) {
                    if (events.isEmpty()) {
                        return;
                    }
                    Map<String, Long> phases = new LinkedHashMap<>();
                    for (TraceEvent e : events) {
                        if (e.phase() != null) {
                            phases.merge(e.phase(), 1L, Long::sum);
                        }
                    }
                    TraceEvent first = events.getFirst();
                    TraceEvent last = events.getLast();
                    result.add(new TraceSummary(traceId, first.sessionId(), events.size(),
                            first.timestamp(), last.timestamp(), phases));
                }
            });
        }
        return result;
    }

    public record TraceEvent(Instant timestamp, String level, String logger, String thread,
                             String traceId, String sessionId, String sourceAgent, String targetSystem,
                             String phase, String message, Map<String, Object> attributes,
                             /* HTTP exchange in flight when this was logged, or null (see HttpExchangeRecorder) */
                             String exchangeId) {
    }

    public record TraceSummary(String traceId, String sessionId, int eventCount,
                               Instant startedAt, Instant endedAt, Map<String, Long> eventsPerPhase) {
    }
}

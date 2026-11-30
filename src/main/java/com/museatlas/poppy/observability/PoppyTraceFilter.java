package com.museatlas.poppy.observability;

import com.museatlas.poppy.protocol.PoppyHeaders;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Server-side half of trace propagation. Runs before Spring Security so that even authentication
 * failures are logged with the caller's trace attributes.
 *
 * <ul>
 *   <li>{@code traceId}     - from W3C {@code traceparent} (or minted if absent)</li>
 *   <li>{@code sessionId}   - from {@code Poppy-Session-Id}</li>
 *   <li>{@code sourceAgent} - from {@code Poppy-Source-Agent}</li>
 *   <li>{@code targetSystem}- the logical system that owns the request path</li>
 *   <li>{@code poppyProtocolPhase} - from {@code Poppy-Phase}</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PoppyTraceFilter extends OncePerRequestFilter {

    /** Path prefix → logical system name. Order matters: first match wins. */
    private static final Map<String, String> SYSTEMS = new LinkedHashMap<>();

    static {
        SYSTEMS.put("/oauth2", "poppy-idp");
        SYSTEMS.put("/.well-known/openid-configuration", "poppy-idp");
        SYSTEMS.put("/userinfo", "poppy-idp");
        SYSTEMS.put("/mcp", "atlas-knowledge-mcp");
        SYSTEMS.put("/sites/lisbon-museums", "lisbon-museums.example");
        SYSTEMS.put("/peers/orion", "orion-concierge");
        SYSTEMS.put("/agents/muse-atlas", "muse-atlas");
        SYSTEMS.put("/api", "muse-atlas-api");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Map<String, String> before = MDC.getCopyOfContextMap();
        try {
            String traceId = PoppyHeaders.traceIdFromTraceparent(request.getHeader(PoppyHeaders.TRACEPARENT));
            if (traceId == null) {
                traceId = TraceContext.newTraceId();
            }
            MDC.put(TraceContext.TRACE_ID, traceId);
            putIfPresent(TraceContext.SESSION_ID, request.getHeader(PoppyHeaders.SESSION_ID));
            String source = request.getHeader(PoppyHeaders.SOURCE_AGENT);
            MDC.put(TraceContext.SOURCE_AGENT, source == null ? "external-client" : source);
            MDC.put(TraceContext.TARGET_SYSTEM, systemFor(request.getRequestURI()));
            putIfPresent(TraceContext.PHASE, request.getHeader(PoppyHeaders.PHASE));
            String exchangeId = request.getHeader(PoppyHeaders.EXCHANGE_ID);
            if (exchangeId != null && exchangeId.matches("x-[0-9a-f]{10}")) {
                MDC.put(TraceContext.EXCHANGE_ID, exchangeId);
            } else {
                MDC.remove(TraceContext.EXCHANGE_ID);
            }
            response.setHeader(PoppyHeaders.TRACE_ID, traceId);
            chain.doFilter(request, response);
        } finally {
            if (before == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(before);
            }
        }
    }

    private static void putIfPresent(String key, String value) {
        if (value != null && !value.isBlank()) {
            MDC.put(key, value);
        }
    }

    public static String systemFor(String path) {
        for (Map.Entry<String, String> entry : SYSTEMS.entrySet()) {
            if (path.startsWith(entry.getKey())) {
                return entry.getValue();
            }
        }
        return "muse-atlas-host";
    }
}

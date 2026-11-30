package com.museatlas.poppy.transport;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.PoppyHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

/**
 * Client-side half of trace propagation. For every outbound protocol request it:
 * <ol>
 *   <li>injects {@code traceparent} + {@code Poppy-*} headers from the current MDC, and</li>
 *   <li>logs the request line and the response status/latency under the current POPPY phase.</li>
 * </ol>
 */
public class PoppyClientInterceptor implements ClientHttpRequestInterceptor {

    private static final Logger log = LoggerFactory.getLogger("com.museatlas.poppy.transport.wire");

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        String traceId = TraceContext.traceId();
        if (traceId != null) {
            request.getHeaders().set(PoppyHeaders.TRACEPARENT,
                    PoppyHeaders.traceparent(traceId, TraceContext.newSpanId()));
        }
        request.getHeaders().set(PoppyHeaders.VERSION, PoppyHeaders.POPPY_VERSION);
        setIfPresent(request, PoppyHeaders.SESSION_ID, TraceContext.sessionId());
        setIfPresent(request, PoppyHeaders.SOURCE_AGENT, TraceContext.sourceAgent());
        PoppyPhase phase = TraceContext.currentPhase(PoppyPhase.DEMO);
        request.getHeaders().set(PoppyHeaders.PHASE, phase.name());

        String target = request.getURI().getPath()
                + (request.getURI().getRawQuery() == null ? "" : "?" + abbreviate(request.getURI().getRawQuery()));
        PoppyLog.of(log, phase).kv("httpMethod", request.getMethod().name()).kv("url", request.getURI().toString())
                .kv("requestBytes", body.length)
                .info("→ {} {}", request.getMethod().name(), target);
        long start = System.nanoTime();
        ClientHttpResponse response = execution.execute(request, body);
        long millis = (System.nanoTime() - start) / 1_000_000;
        PoppyLog.of(log, phase).kv("httpMethod", request.getMethod().name()).kv("url", request.getURI().toString())
                .kv("httpStatus", response.getStatusCode().value()).kv("durationMs", millis)
                .info("← {} {} ({} ms)", response.getStatusCode().value(), request.getURI().getPath(), millis);
        return response;
    }

    private static void setIfPresent(HttpRequest request, String header, String value) {
        if (value != null) {
            request.getHeaders().set(header, value);
        }
    }

    private static String abbreviate(String query) {
        return query.length() <= 60 ? query : query.substring(0, 57) + "...";
    }
}

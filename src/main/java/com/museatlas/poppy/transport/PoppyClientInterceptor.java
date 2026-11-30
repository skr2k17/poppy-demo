package com.museatlas.poppy.transport;

import com.museatlas.poppy.observability.HttpExchangeRecorder;
import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.PoppyTraceFilter;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.PoppyHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Map;

/**
 * Client-side half of trace propagation. For every outbound protocol request it:
 * <ol>
 *   <li>injects {@code traceparent} + {@code Poppy-*} headers from the current MDC,</li>
 *   <li>gives the call an exchange id ({@code Poppy-Exchange-Id} header and {@code exchangeId} MDC
 *       attribute) so every log line written on either side during the call can be tied to it,</li>
 *   <li>logs the request line and the response status/latency under the current POPPY phase, and</li>
 *   <li>keeps a masked copy of the full exchange in {@link HttpExchangeRecorder} for the simulator UI.</li>
 * </ol>
 */
public class PoppyClientInterceptor implements ClientHttpRequestInterceptor {

    private static final Logger log = LoggerFactory.getLogger("com.museatlas.poppy.transport.wire");

    private final HttpExchangeRecorder recorder;

    public PoppyClientInterceptor(HttpExchangeRecorder recorder) {
        this.recorder = recorder;
    }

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

        String parentId = TraceContext.exchangeId();
        String exchangeId = "x-" + TraceContext.newSpanId().substring(0, 10);
        request.getHeaders().set(PoppyHeaders.EXCHANGE_ID, exchangeId);

        try (var scope = TraceContext.put(Map.of(TraceContext.EXCHANGE_ID, exchangeId))) {
            String target = request.getURI().getPath()
                    + (request.getURI().getRawQuery() == null ? "" : "?" + abbreviate(request.getURI().getRawQuery()));
            PoppyLog.of(log, phase).kv("httpMethod", request.getMethod().name()).kv("url", request.getURI().toString())
                    .kv("requestBytes", body.length)
                    .info("→ {} {}", request.getMethod().name(), target);
            Instant startedAt = Instant.now();
            long start = System.nanoTime();
            HttpHeaders sentHeaders = HttpHeaders.copyOf(request.getHeaders());
            ClientHttpResponse response;
            try {
                response = execution.execute(request, body);
            } catch (IOException | RuntimeException e) {
                record(exchangeId, parentId, traceId, phase, startedAt, start, request, sentHeaders, body,
                        null, null, e.getClass().getSimpleName() + ": " + e.getMessage());
                throw e;
            }
            BufferedResponse buffered = new BufferedResponse(response);
            long millis = (System.nanoTime() - start) / 1_000_000;
            record(exchangeId, parentId, traceId, phase, startedAt, start, request, sentHeaders, body, buffered,
                    buffered.bytes, null);
            PoppyLog.of(log, phase).kv("httpMethod", request.getMethod().name()).kv("url", request.getURI().toString())
                    .kv("httpStatus", buffered.getStatusCode().value()).kv("durationMs", millis)
                    .info("← {} {} ({} ms)", buffered.getStatusCode().value(), request.getURI().getPath(), millis);
            return buffered;
        }
    }

    private void record(String id, String parentId, String traceId, PoppyPhase phase, Instant startedAt, long start,
                        HttpRequest request, HttpHeaders sentHeaders, byte[] body, ClientHttpResponse response,
                        byte[] responseBody, String error) throws IOException {
        long millis = (System.nanoTime() - start) / 1_000_000;
        HttpHeaders responseHeaders = response == null ? null : response.getHeaders();
        recorder.record(new HttpExchangeRecorder.HttpExchange(
                id, parentId, traceId, TraceContext.sessionId(), TraceContext.sourceAgent(),
                PoppyTraceFilter.systemFor(request.getURI().getPath()), phase.name(), startedAt, millis,
                request.getMethod().name(), request.getURI().toString(),
                HttpExchangeRecorder.message(sentHeaders, body),
                response == null ? null : response.getStatusCode().value(),
                response == null ? null : response.getStatusText(),
                response == null ? null : HttpExchangeRecorder.message(responseHeaders, responseBody),
                HttpExchangeRecorder.cookies(sentHeaders, responseHeaders),
                error));
    }

    private static void setIfPresent(HttpRequest request, String header, String value) {
        if (value != null) {
            request.getHeaders().set(header, value);
        }
    }

    private static String abbreviate(String query) {
        return query.length() <= 60 ? query : query.substring(0, 57) + "...";
    }

    /** Reads the response body once so it can be both recorded and handed to the caller. */
    private static final class BufferedResponse implements ClientHttpResponse {
        private final ClientHttpResponse delegate;
        private final byte[] bytes;

        BufferedResponse(ClientHttpResponse delegate) throws IOException {
            this.delegate = delegate;
            try (InputStream in = delegate.getBody()) {
                this.bytes = in.readAllBytes();
            }
        }

        @Override
        public HttpStatusCode getStatusCode() throws IOException {
            return delegate.getStatusCode();
        }

        @Override
        public String getStatusText() throws IOException {
            return delegate.getStatusText();
        }

        @Override
        public HttpHeaders getHeaders() {
            return delegate.getHeaders();
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(bytes);
        }

        @Override
        public void close() {
            delegate.close();
        }
    }
}

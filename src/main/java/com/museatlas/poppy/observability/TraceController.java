package com.museatlas.poppy.observability;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Trace inspection API backed by {@link TraceRecorder} and {@link HttpExchangeRecorder}. */
@RestController
@RequestMapping("/api")
public class TraceController {

    private final TraceRecorder recorder;
    private final HttpExchangeRecorder exchanges;

    public TraceController(TraceRecorder recorder, HttpExchangeRecorder exchanges) {
        this.recorder = recorder;
        this.exchanges = exchanges;
    }

    @GetMapping("/traces")
    public List<TraceRecorder.TraceSummary> traces() {
        return recorder.summaries();
    }

    /**
     * @param phase  optional {@code poppyProtocolPhase} filter, e.g. {@code A2A_HANDSHAKE}
     * @param system optional filter matching either sourceAgent or targetSystem
     */
    @GetMapping("/traces/{traceId}")
    public List<TraceRecorder.TraceEvent> trace(@PathVariable String traceId,
                                                @RequestParam(required = false) String phase,
                                                @RequestParam(required = false) String system) {
        return recorder.events(traceId).stream()
                .filter(e -> phase == null || phase.equalsIgnoreCase(e.phase()))
                .filter(e -> system == null || system.equals(e.sourceAgent()) || system.equals(e.targetSystem()))
                .toList();
    }

    /** Every HTTP exchange made during a trace: request and response headers, bodies and cookies (masked). */
    @GetMapping("/traces/{traceId}/exchanges")
    public List<HttpExchangeRecorder.HttpExchange> exchanges(@PathVariable String traceId) {
        return exchanges.forTrace(traceId);
    }

    @GetMapping("/exchanges/{exchangeId}")
    public ResponseEntity<HttpExchangeRecorder.HttpExchange> exchange(@PathVariable String exchangeId) {
        HttpExchangeRecorder.HttpExchange exchange = exchanges.get(exchangeId);
        return exchange == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(exchange);
    }
}

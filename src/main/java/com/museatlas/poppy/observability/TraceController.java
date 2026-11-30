package com.museatlas.poppy.observability;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Trace inspection API backed by {@link TraceRecorder}. */
@RestController
@RequestMapping("/api/traces")
public class TraceController {

    private final TraceRecorder recorder;

    public TraceController(TraceRecorder recorder) {
        this.recorder = recorder;
    }

    @GetMapping
    public List<TraceRecorder.TraceSummary> traces() {
        return recorder.summaries();
    }

    /**
     * @param phase  optional {@code poppyProtocolPhase} filter, e.g. {@code A2A_HANDSHAKE}
     * @param system optional filter matching either sourceAgent or targetSystem
     */
    @GetMapping("/{traceId}")
    public List<TraceRecorder.TraceEvent> trace(@PathVariable String traceId,
                                                @RequestParam(required = false) String phase,
                                                @RequestParam(required = false) String system) {
        return recorder.events(traceId).stream()
                .filter(e -> phase == null || phase.equalsIgnoreCase(e.phase()))
                .filter(e -> system == null || system.equals(e.sourceAgent()) || system.equals(e.targetSystem()))
                .toList();
    }
}

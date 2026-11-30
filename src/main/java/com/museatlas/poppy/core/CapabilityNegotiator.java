package com.museatlas.poppy.core;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * POPPY capability negotiation: the agreed set is the intersection of what Muse Atlas supports and
 * what the counterpart advertises; negotiation fails if any capability Muse Atlas <em>requires</em>
 * for the current intent is absent.
 */
@Component
public class CapabilityNegotiator {

    private static final Logger log = LoggerFactory.getLogger(CapabilityNegotiator.class);

    public Result negotiate(AgentSession session, String target, Collection<String> supported,
                            Collection<String> advertised, Collection<String> required) {
        List<String> agreed = new ArrayList<>(supported);
        agreed.retainAll(advertised);
        List<String> missing = new ArrayList<>(required);
        missing.removeAll(agreed);
        List<String> ignored = new ArrayList<>(advertised);
        ignored.removeAll(agreed);
        Result result = new Result(target, List.copyOf(agreed), List.copyOf(missing), List.copyOf(ignored));
        session.recordNegotiation(target, result);

        PoppyLog.Event event = PoppyLog.of(log, PoppyPhase.CAPABILITY_NEGOTIATION)
                .kv("target", target).kv("agreed", agreed).kv("missingRequired", missing).kv("unused", ignored);
        if (!missing.isEmpty()) {
            event.error("Negotiation with '{}' FAILED - required capabilities missing: {}", target, missing);
            throw new IllegalStateException("Capability negotiation failed with " + target + ": missing " + missing);
        }
        event.info("Negotiated with '{}': agreed={} (unused peer capabilities: {})", target, agreed, ignored);
        return result;
    }

    public record Result(String target, List<String> agreed, List<String> missingRequired, List<String> unused) {
    }
}

package com.museatlas.poppy.core;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only view of Muse Atlas sessions (state machine history, context memory, negotiations). */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    private final SessionManager sessions;

    public SessionController(SessionManager sessions) {
        this.sessions = sessions;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return sessions.all().stream()
                .sorted(Comparator.comparing(AgentSession::createdAt))
                .map(s -> Map.<String, Object>of("sessionId", s.id(), "state", s.state(), "goal", s.userGoal(),
                        "traceIds", s.traceIds()))
                .toList();
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> get(@PathVariable String id) {
        return sessions.find(id).map(s -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("sessionId", s.id());
            view.put("goal", s.userGoal());
            view.put("state", s.state());
            view.put("user", s.userGrant() == null ? null : s.userGrant().subject());
            view.put("traceIds", s.traceIds());
            view.put("transitions", s.transitions());
            view.put("negotiatedCapabilities", s.negotiated());
            view.put("delegatedTokenAudiences", s.delegatedTokens().keySet());
            view.put("context", s.context());
            return ResponseEntity.ok(view);
        }).orElse(ResponseEntity.notFound().build());
    }
}

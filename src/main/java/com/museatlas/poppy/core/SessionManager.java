package com.museatlas.poppy.core;

import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class SessionManager {

    private final Map<String, AgentSession> sessions = new ConcurrentHashMap<>();

    public AgentSession open(String goal) {
        AgentSession session = new AgentSession(goal);
        sessions.put(session.id(), session);
        return session;
    }

    public Optional<AgentSession> find(String id) {
        return Optional.ofNullable(sessions.get(id));
    }

    public Collection<AgentSession> all() {
        return sessions.values();
    }
}

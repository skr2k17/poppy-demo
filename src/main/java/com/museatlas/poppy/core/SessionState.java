package com.museatlas.poppy.core;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** Muse Atlas session lifecycle. Illegal transitions are rejected. */
public enum SessionState {
    CREATED, AUTHENTICATING, AUTHENTICATED, PLANNING, EXECUTING, DELEGATING, AWAITING_PEER, COMPLETED, FAILED;

    private static final Map<SessionState, Set<SessionState>> ALLOWED = Map.of(
            CREATED, EnumSet.of(AUTHENTICATING, FAILED),
            AUTHENTICATING, EnumSet.of(AUTHENTICATED, FAILED),
            AUTHENTICATED, EnumSet.of(PLANNING, FAILED),
            PLANNING, EnumSet.of(EXECUTING, FAILED),
            EXECUTING, EnumSet.of(DELEGATING, COMPLETED, FAILED),
            DELEGATING, EnumSet.of(AWAITING_PEER, EXECUTING, FAILED),
            AWAITING_PEER, EnumSet.of(EXECUTING, FAILED),
            COMPLETED, EnumSet.noneOf(SessionState.class),
            FAILED, EnumSet.noneOf(SessionState.class));

    public boolean canTransitionTo(SessionState next) {
        return ALLOWED.get(this).contains(next);
    }
}

package com.museatlas.poppy.security;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Per-resource audience binding and per-operation scope checks (POPPY 1.0 §auth). */
public final class AudienceGuard {

    private static final Logger log = LoggerFactory.getLogger(AudienceGuard.class);

    private AudienceGuard() {
    }

    public static void requireAudience(Jwt jwt, String audience) {
        if (jwt == null || jwt.getAudience() == null || !jwt.getAudience().contains(audience)) {
            PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_VERIFY).kv("expectedAud", audience)
                    .warn("✘ Token audience {} does not include '{}'", jwt == null ? null : jwt.getAudience(), audience);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "invalid_audience");
        }
    }

    public static boolean hasScope(Jwt jwt, String scope) {
        return PoppyTokenService.scopes(jwt.getClaimAsString("scope")).contains(scope);
    }

    public static void requireScope(Jwt jwt, String scope) {
        if (!hasScope(jwt, scope)) {
            PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_VERIFY).kv("requiredScope", scope)
                    .warn("✘ Token lacks required scope '{}'", scope);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "insufficient_scope: " + scope);
        }
    }

    /** Returns the acting agent from the RFC 8693 {@code act} claim, or null for non-delegated tokens. */
    public static String actor(Jwt jwt) {
        Object act = jwt.getClaims().get("act");
        if (act instanceof Map<?, ?> map && map.get("sub") != null) {
            return String.valueOf(map.get("sub"));
        }
        return null;
    }
}

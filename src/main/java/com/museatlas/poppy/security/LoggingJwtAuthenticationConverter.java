package com.museatlas.poppy.security;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

/**
 * Standard scope → authority conversion, plus a trace line for every verified bearer token
 * showing the full delegation chain (subject, actor, audience, scopes).
 */
public class LoggingJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private static final Logger log = LoggerFactory.getLogger(LoggingJwtAuthenticationConverter.class);

    private final JwtAuthenticationConverter delegate = new JwtAuthenticationConverter();

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        String actor = AudienceGuard.actor(jwt);
        PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_VERIFY)
                .kv("sub", jwt.getSubject()).kv("act", actor).kv("aud", jwt.getAudience())
                .kv("scope", jwt.getClaimAsString("scope")).kv("jti", jwt.getId())
                .info("✔ Bearer token verified (RS256, iss ok, not expired): sub={} act={} aud={}",
                        jwt.getSubject(), actor == null ? "-" : actor, jwt.getAudience());
        return delegate.convert(jwt);
    }
}

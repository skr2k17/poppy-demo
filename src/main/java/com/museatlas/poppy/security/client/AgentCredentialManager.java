package com.museatlas.poppy.security.client;

import com.museatlas.poppy.core.AgentSession;
import com.museatlas.poppy.core.MuseAtlasIdentity;
import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.security.PoppyAuthProperties;
import com.museatlas.poppy.security.PoppyScopes;
import com.museatlas.poppy.security.PoppyTokenService;
import com.museatlas.poppy.security.TokenResponse;
import com.museatlas.poppy.transport.PoppyEndpoints;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Muse Atlas credential management (client side of the POPPY OAuth profile).
 *
 * <ul>
 *   <li>{@link #authenticateUser} - OIDC authorization code + PKCE; verifies the id_token via JWKS</li>
 *   <li>{@link #delegatedToken}   - RFC 8693 exchange of the delegation grant for an audience-bound,
 *       down-scoped token per target system, cached on the session</li>
 * </ul>
 */
@Component
public class AgentCredentialManager {

    private static final Logger log = LoggerFactory.getLogger(AgentCredentialManager.class);
    private static final List<String> REQUESTED_USER_SCOPES = List.of(
            "openid", "profile", "email", PoppyScopes.DELEGATE,
            PoppyScopes.MCP_TOOLS_READ, PoppyScopes.MCP_TOOLS_EXECUTE, PoppyScopes.MCP_RESOURCES_READ,
            PoppyScopes.MCP_PROMPTS_READ, PoppyScopes.WEB_BROWSE, PoppyScopes.WEB_INTERACT,
            PoppyScopes.A2A_DISCOVER, PoppyScopes.A2A_HANDSHAKE, PoppyScopes.A2A_MESSAGE, PoppyScopes.A2A_DELEGATE);

    private final RestClient http;
    private final OAuthTokenClient tokenClient;
    private final PoppyEndpoints endpoints;
    private final PoppyAuthProperties properties;
    private final SecureRandom random = new SecureRandom();

    public AgentCredentialManager(RestClient poppyRestClient, OAuthTokenClient tokenClient, PoppyEndpoints endpoints,
                                  PoppyAuthProperties properties) {
        this.http = poppyRestClient;
        this.tokenClient = tokenClient;
        this.endpoints = endpoints;
        this.properties = properties;
    }

    public UserGrant authenticateUser(AgentSession session) {
        try (var hop = TraceContext.route(MuseAtlasIdentity.SHORT_NAME, "poppy-idp", PoppyPhase.AUTH_AUTHORIZE)) {
            return runAuthorizationCodeFlow(session);
        }
    }

    private UserGrant runAuthorizationCodeFlow(AgentSession session) {
        PoppyAuthProperties.Client self = selfRegistration();
        String verifier = randomUrlToken(32);
        String state = randomUrlToken(12);
        String nonce = randomUrlToken(12);

        // 1. Discovery
        Map<String, Object> discovery = http.get().uri(endpoints.url("/.well-known/openid-configuration"))
                .retrieve().body(new ParameterizedTypeReference<>() {});
        PoppyLog.of(log, PoppyPhase.AUTH_AUTHORIZE).kv("issuer", discovery.get("issuer"))
                .kv("grantTypes", discovery.get("grant_types_supported"))
                .info("Discovered IdP '{}' (POPPY {}), PKCE methods {}", discovery.get("issuer"),
                        discovery.get("poppy_version"), discovery.get("code_challenge_methods_supported"));

        // 2. Authorization request (front channel, simulated user-agent)
        URI authorize = UriComponentsBuilder.fromUriString(String.valueOf(discovery.get("authorization_endpoint")))
                .queryParam("response_type", "code")
                .queryParam("client_id", MuseAtlasIdentity.CLIENT_ID)
                .queryParam("redirect_uri", self.redirectUri())
                .queryParam("scope", String.join(" ", REQUESTED_USER_SCOPES))
                .queryParam("state", state)
                .queryParam("nonce", nonce)
                .queryParam("code_challenge", PoppyTokenService.s256(verifier))
                .queryParam("code_challenge_method", "S256")
                .encode().build().toUri();
        PoppyLog.of(log, PoppyPhase.AUTH_AUTHORIZE).kv("scopeCount", REQUESTED_USER_SCOPES.size())
                .info("Requesting user delegation: {} scopes, PKCE S256, state+nonce bound to session {}",
                        REQUESTED_USER_SCOPES.size(), session.id());
        ResponseEntity<Void> redirect = http.get().uri(authorize).retrieve().toBodilessEntity();
        URI location = redirect.getHeaders().getLocation();
        if (location == null) {
            throw new IllegalStateException("authorization endpoint did not redirect");
        }
        MultiValueMap<String, String> query = UriComponentsBuilder.fromUri(location).build().getQueryParams();
        if (!state.equals(query.getFirst("state"))) {
            throw new IllegalStateException("OAuth state mismatch - possible CSRF");
        }
        PoppyLog.of(log, PoppyPhase.AUTH_AUTHORIZE).info("Authorization code received at redirect_uri, state verified");

        // 3. Code redemption (back channel)
        TokenResponse tokens;
        try (var ignored = TraceContext.phase(PoppyPhase.AUTH_TOKEN_ISSUE)) {
            tokens = tokenClient.authorizationCode(MuseAtlasIdentity.CLIENT_ID, self.secret(),
                    query.getFirst("code"), verifier, self.redirectUri());
        }

        // 4. ID token validation against the published JWKS
        Jwt idToken;
        try (var ignored = TraceContext.phase(PoppyPhase.AUTH_TOKEN_VERIFY)) {
            idToken = verifyIdToken(tokens.idToken(), nonce);
        }
        UserGrant grant = new UserGrant(idToken.getSubject(), idToken.getClaimAsString("name"),
                idToken.getClaimAsString("email"), tokens.accessToken(), PoppyTokenService.scopes(tokens.scope()),
                Instant.now().plusSeconds(tokens.expiresIn()));
        PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_VERIFY).kv("subject", grant.subject())
                .kv("scope", tokens.scope())
                .info("id_token verified (signature via JWKS, iss, aud, nonce). Acting for '{}' <{}>",
                        grant.name(), grant.subject());
        return grant;
    }

    /** Returns a cached or freshly exchanged token bound to {@code audience}. */
    public String delegatedToken(AgentSession session, String audience, Collection<String> scopes) {
        String scope = String.join(" ", scopes);
        String cacheKey = audience + "|" + scope;
        AgentSession.CachedToken cached = session.delegatedTokens().get(cacheKey);
        if (cached != null && cached.isValid()) {
            PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_EXCHANGE).kv("aud", audience)
                    .info("Reusing cached delegated token for '{}' (expires {})", audience, cached.expiresAt());
            return cached.accessToken();
        }
        UserGrant grant = session.userGrant();
        if (grant == null) {
            throw new IllegalStateException("session " + session.id() + " is not authenticated");
        }
        TokenResponse response;
        try (var ignored = TraceContext.route(MuseAtlasIdentity.SHORT_NAME, "poppy-idp", PoppyPhase.AUTH_TOKEN_EXCHANGE)) {
            PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_EXCHANGE).kv("aud", audience).kv("scope", scope)
                    .info("Exchanging delegation grant for audience '{}' with least-privilege scopes [{}]", audience, scope);
            response = tokenClient.exchange(MuseAtlasIdentity.CLIENT_ID, selfRegistration().secret(),
                    grant.accessToken(), audience, scope);
        }
        session.delegatedTokens().put(cacheKey, new AgentSession.CachedToken(audience, response.scope(),
                response.accessToken(), Instant.now().plusSeconds(response.expiresIn())));
        return response.accessToken();
    }

    private Jwt verifyIdToken(String idToken, String expectedNonce) {
        Map<String, Object> jwks = http.get().uri(endpoints.url("/oauth2/jwks"))
                .retrieve().body(new ParameterizedTypeReference<>() {});
        try {
            RSAKey key = JWKSet.parse(jwks).getKeys().getFirst().toRSAKey();
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build();
            OAuth2TokenValidator<Jwt> validator = new DelegatingOAuth2TokenValidator<>(
                    JwtValidators.createDefaultWithIssuer(properties.issuer()),
                    new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(MuseAtlasIdentity.CLIENT_ID)),
                    new JwtClaimValidator<String>("nonce", expectedNonce::equals));
            decoder.setJwtValidator(validator);
            return decoder.decode(idToken);
        } catch (java.text.ParseException | com.nimbusds.jose.JOSEException e) {
            throw new IllegalStateException("invalid JWKS", e);
        }
    }

    private PoppyAuthProperties.Client selfRegistration() {
        return properties.clients().get(MuseAtlasIdentity.CLIENT_ID);
    }

    private String randomUrlToken(int bytes) {
        byte[] buffer = new byte[bytes];
        random.nextBytes(buffer);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
    }
}

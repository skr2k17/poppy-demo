package com.museatlas.poppy.security;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Authorization-server logic of the simulated POPPY identity provider.
 *
 * <p>POPPY 1.0 OAuth profile implemented here:
 * <ol>
 *   <li><b>User delegation</b> - authorization code + PKCE (S256) with OIDC {@code id_token}. The resulting
 *       access token is the user's <em>delegation grant</em> to the agent and carries {@code poppy:delegate}.</li>
 *   <li><b>Per-target tokens</b> - RFC 8693 token exchange. The agent trades the delegation grant for a short-lived,
 *       audience-restricted (RFC 8707 style), down-scoped token whose {@code act} claim names the agent.
 *       Every downstream system therefore sees <em>who</em> (sub) and <em>through which agent</em> (act).</li>
 *   <li><b>Service identity</b> - client credentials for agent/server-to-agent calls (e.g. MCP sampling callbacks).</li>
 * </ol>
 */
@Service
public class PoppyTokenService {

    private static final Logger log = LoggerFactory.getLogger(PoppyTokenService.class);
    private static final Duration CODE_TTL = Duration.ofMinutes(2);

    private final PoppyAuthProperties properties;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, PendingAuthorization> codes = new ConcurrentHashMap<>();

    public PoppyTokenService(PoppyAuthProperties properties, PoppyKeyService keys, JwtDecoder decoder) {
        this.properties = properties;
        this.encoder = new NimbusJwtEncoder(keys.jwkSource());
        this.decoder = decoder;
    }

    // ------------------------------------------------------------------------------------------
    // Client authentication
    // ------------------------------------------------------------------------------------------

    public PoppyAuthProperties.Client authenticateClient(String clientId, String secret) {
        PoppyAuthProperties.Client client = properties.clients().get(clientId);
        if (client == null || secret == null || !MessageDigest.isEqual(
                client.secret().getBytes(StandardCharsets.UTF_8), secret.getBytes(StandardCharsets.UTF_8))) {
            throw new OAuthException("invalid_client", "client authentication failed", HttpStatus.UNAUTHORIZED);
        }
        return client;
    }

    // ------------------------------------------------------------------------------------------
    // Authorization code + PKCE
    // ------------------------------------------------------------------------------------------

    /** Handles /oauth2/authorize and returns the redirect URI carrying the code. */
    public String authorize(String clientId, String redirectUri, String responseType, String scope, String state,
                            String codeChallenge, String codeChallengeMethod, String nonce) {
        PoppyAuthProperties.Client client = properties.clients().get(clientId);
        if (client == null) {
            throw new OAuthException("invalid_client", "unknown client_id");
        }
        if (!"code".equals(responseType)) {
            throw new OAuthException("unsupported_response_type", "only response_type=code is supported");
        }
        if (!redirectUri.equals(client.redirectUri())) {
            throw new OAuthException("invalid_request", "redirect_uri mismatch");
        }
        if (codeChallenge == null || !"S256".equals(codeChallengeMethod)) {
            throw new OAuthException("invalid_request", "POPPY requires PKCE with S256");
        }
        Set<String> granted = requireSubset(scopes(scope), client.scopes(), "client is not registered for scope");
        PoppyAuthProperties.DemoUser user = properties.demoUser();

        // Simulated user authentication + consent screen: the demo user approves everything requested.
        PoppyLog.of(log, PoppyPhase.AUTH_AUTHORIZE)
                .kv("clientId", clientId).kv("subject", user.subject()).kv("scope", String.join(" ", granted))
                .info("User '{}' authenticated and granted consent to client '{}' for {} scopes (simulated consent screen)",
                        user.name(), clientId, granted.size());

        String code = randomToken();
        codes.put(code, new PendingAuthorization(clientId, redirectUri, granted, codeChallenge, nonce,
                user, Instant.now().plus(CODE_TTL)));
        return UriComponentsBuilder.fromUriString(redirectUri)
                .queryParam("code", code)
                .queryParam("state", state)
                .build().toUriString();
    }

    public TokenResponse redeemAuthorizationCode(String clientId, PoppyAuthProperties.Client client, String code,
                                                 String codeVerifier, String redirectUri) {
        requireGrant(client, "authorization_code");
        PendingAuthorization pending = code == null ? null : codes.remove(code); // single use
        if (pending == null || pending.expiresAt().isBefore(Instant.now()) || !pending.clientId().equals(clientId)) {
            throw new OAuthException("invalid_grant", "authorization code is invalid, expired or already used");
        }
        if (!pending.redirectUri().equals(redirectUri)) {
            throw new OAuthException("invalid_grant", "redirect_uri mismatch");
        }
        if (codeVerifier == null || !pending.codeChallenge().equals(s256(codeVerifier))) {
            throw new OAuthException("invalid_grant", "PKCE verification failed");
        }
        PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_ISSUE).kv("pkce", "S256").info("PKCE code_verifier matches code_challenge");

        Instant now = Instant.now();
        Instant exp = now.plus(properties.accessTokenTtl());
        String scope = String.join(" ", pending.scopes());
        String accessToken = mint(JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .subject(pending.user().subject())
                .audience(List.of(PoppyScopes.AUD_MUSE_ATLAS))
                .issuedAt(now).expiresAt(exp).id(UUID.randomUUID().toString())
                .claim("client_id", clientId)
                .claim("scope", scope)
                .claim("poppy_grant", "user_delegation")
                .build());
        String idToken = mint(JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .subject(pending.user().subject())
                .audience(List.of(clientId))
                .issuedAt(now).expiresAt(exp)
                .claim("azp", clientId)
                .claim("auth_time", now.getEpochSecond())
                .claim("nonce", pending.nonce())
                .claim("name", pending.user().name())
                .claim("email", pending.user().email())
                .build());

        PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_ISSUE)
                .kv("grantType", "authorization_code").kv("subject", pending.user().subject())
                .kv("aud", PoppyScopes.AUD_MUSE_ATLAS).kv("scope", scope)
                .info("Issued user delegation grant (access_token + OIDC id_token) to '{}' for subject '{}'",
                        clientId, pending.user().subject());
        return new TokenResponse(accessToken, "Bearer", properties.accessTokenTtl().toSeconds(), scope, idToken, null);
    }

    // ------------------------------------------------------------------------------------------
    // Client credentials
    // ------------------------------------------------------------------------------------------

    public TokenResponse clientCredentials(String clientId, PoppyAuthProperties.Client client, String scope,
                                           String audience) {
        requireGrant(client, "client_credentials");
        Set<String> granted = requireSubset(scopes(scope), client.scopes(), "client is not registered for scope");
        requireAudience(client, audience);
        Instant now = Instant.now();
        String token = mint(JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .subject("agent:" + clientId)
                .audience(List.of(audience))
                .issuedAt(now).expiresAt(now.plus(properties.accessTokenTtl()))
                .id(UUID.randomUUID().toString())
                .claim("client_id", clientId)
                .claim("scope", String.join(" ", granted))
                .claim("poppy_grant", "service_identity")
                .build());
        PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_ISSUE)
                .kv("grantType", "client_credentials").kv("clientId", clientId).kv("aud", audience)
                .kv("scope", String.join(" ", granted))
                .info("Issued service-identity token to '{}' for audience '{}'", clientId, audience);
        return new TokenResponse(token, "Bearer", properties.accessTokenTtl().toSeconds(),
                String.join(" ", granted), null, null);
    }

    // ------------------------------------------------------------------------------------------
    // RFC 8693 token exchange
    // ------------------------------------------------------------------------------------------

    public TokenResponse exchange(String clientId, PoppyAuthProperties.Client client, String subjectToken,
                                  String subjectTokenType, String audience, String scope) {
        requireGrant(client, PoppyScopes.GRANT_TOKEN_EXCHANGE);
        if (!PoppyScopes.TOKEN_TYPE_ACCESS.equals(subjectTokenType)) {
            throw new OAuthException("invalid_request", "subject_token_type must be " + PoppyScopes.TOKEN_TYPE_ACCESS);
        }
        Jwt subject;
        try {
            subject = decoder.decode(subjectToken);
        } catch (JwtException e) {
            throw new OAuthException("invalid_grant", "subject_token rejected: " + e.getMessage());
        }
        Set<String> subjectScopes = scopes(subject.getClaimAsString("scope"));
        if (!subjectScopes.contains(PoppyScopes.DELEGATE)) {
            throw new OAuthException("invalid_grant", "subject_token does not authorize delegation (poppy:delegate)");
        }
        if (!clientId.equals(subject.getClaimAsString("client_id"))) {
            throw new OAuthException("invalid_grant", "subject_token was not issued to this client");
        }
        requireAudience(client, audience);
        Set<String> requested = scopes(scope);
        requireSubset(requested, client.scopes(), "client is not registered for scope");
        requireSubset(requested, subjectScopes, "user did not delegate scope");

        // Chain actors if the subject token is itself delegated (RFC 8693 §4.1 nested "act").
        Map<String, Object> act = new LinkedHashMap<>();
        act.put("sub", "agent:" + clientId);
        Object priorAct = subject.getClaims().get("act");
        if (priorAct != null) {
            act.put("act", priorAct);
        }
        Instant now = Instant.now();
        String token = mint(JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .subject(subject.getSubject())
                .audience(List.of(audience))
                .issuedAt(now).expiresAt(now.plus(properties.exchangedTokenTtl()))
                .id(UUID.randomUUID().toString())
                .claim("client_id", clientId)
                .claim("scope", String.join(" ", requested))
                .claim("act", act)
                .claim("poppy_grant", "delegated_access")
                .claim("poppy_parent_jti", subject.getId())
                .build());
        PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_EXCHANGE)
                .kv("subject", subject.getSubject()).kv("actor", act.get("sub")).kv("aud", audience)
                .kv("scope", String.join(" ", requested))
                .info("Token exchange: '{}' acting for '{}' → audience '{}' scopes [{}] (down-scoped from {} delegated scopes)",
                        act.get("sub"), subject.getSubject(), audience, String.join(" ", requested), subjectScopes.size());
        return new TokenResponse(token, "Bearer", properties.exchangedTokenTtl().toSeconds(),
                String.join(" ", requested), null, PoppyScopes.TOKEN_TYPE_ACCESS);
    }

    // ------------------------------------------------------------------------------------------

    private String mint(JwtClaimsSet claims) {
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(PoppyKeyService.KEY_ID).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private static void requireGrant(PoppyAuthProperties.Client client, String grant) {
        if (!client.grantTypes().contains(grant)) {
            throw new OAuthException("unauthorized_client", "client may not use grant " + grant);
        }
    }

    private static void requireAudience(PoppyAuthProperties.Client client, String audience) {
        if (audience == null || client.audiences() == null || !client.audiences().contains(audience)) {
            throw new OAuthException("invalid_target", "audience not permitted for client: " + audience);
        }
    }

    private static Set<String> requireSubset(Set<String> requested, java.util.Collection<String> allowed, String msg) {
        Set<String> missing = new LinkedHashSet<>(requested);
        missing.removeAll(allowed);
        if (!missing.isEmpty()) {
            throw new OAuthException("invalid_scope", msg + ": " + missing);
        }
        return requested;
    }

    public static Set<String> scopes(String scope) {
        if (scope == null || scope.isBlank()) {
            return new LinkedHashSet<>();
        }
        return new LinkedHashSet<>(Arrays.asList(scope.trim().split("\\s+")));
    }

    public static String s256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String randomToken() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private record PendingAuthorization(String clientId, String redirectUri, Set<String> scopes, String codeChallenge,
                                        String nonce, PoppyAuthProperties.DemoUser user, Instant expiresAt) {
    }
}

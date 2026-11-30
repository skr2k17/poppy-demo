package com.museatlas.poppy.security;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.transport.PoppyEndpoints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HTTP surface of the simulated POPPY identity provider ("poppy-idp").
 */
@RestController
public class IdentityProviderController {

    private static final Logger log = LoggerFactory.getLogger(IdentityProviderController.class);

    private final PoppyTokenService tokens;
    private final PoppyKeyService keys;
    private final PoppyAuthProperties properties;
    private final PoppyEndpoints endpoints;

    public IdentityProviderController(PoppyTokenService tokens, PoppyKeyService keys,
                                      PoppyAuthProperties properties, PoppyEndpoints endpoints) {
        this.tokens = tokens;
        this.keys = keys;
        this.properties = properties;
        this.endpoints = endpoints;
    }

    /** OIDC Discovery 1.0 + RFC 8414 metadata, with POPPY extension members. */
    @GetMapping("/.well-known/openid-configuration")
    public Map<String, Object> discovery() {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("issuer", properties.issuer());
        doc.put("authorization_endpoint", endpoints.url("/oauth2/authorize"));
        doc.put("token_endpoint", endpoints.url("/oauth2/token"));
        doc.put("jwks_uri", endpoints.url("/oauth2/jwks"));
        doc.put("userinfo_endpoint", endpoints.url("/userinfo"));
        doc.put("response_types_supported", List.of("code"));
        doc.put("grant_types_supported",
                List.of("authorization_code", "client_credentials", PoppyScopes.GRANT_TOKEN_EXCHANGE));
        doc.put("code_challenge_methods_supported", List.of("S256"));
        doc.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic"));
        doc.put("id_token_signing_alg_values_supported", List.of("RS256"));
        doc.put("subject_types_supported", List.of("public"));
        doc.put("poppy_version", "1.0");
        doc.put("poppy_delegation_scope", PoppyScopes.DELEGATE);
        doc.put("poppy_actor_claim", "act");
        return doc;
    }

    @GetMapping("/oauth2/jwks")
    public Map<String, Object> jwks() {
        return keys.publicJwks();
    }

    @GetMapping("/oauth2/authorize")
    public ResponseEntity<Void> authorize(@RequestParam("client_id") String clientId,
                                          @RequestParam("redirect_uri") String redirectUri,
                                          @RequestParam("response_type") String responseType,
                                          @RequestParam("scope") String scope,
                                          @RequestParam("state") String state,
                                          @RequestParam(value = "code_challenge", required = false) String challenge,
                                          @RequestParam(value = "code_challenge_method", required = false) String method,
                                          @RequestParam(value = "nonce", required = false) String nonce) {
        String location = tokens.authorize(clientId, redirectUri, responseType, scope, state, challenge, method, nonce);
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(location)).build();
    }

    @PostMapping(value = "/oauth2/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public TokenResponse token(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                               @RequestParam Map<String, String> form) {
        String[] credentials = basicCredentials(authorization);
        PoppyAuthProperties.Client client = tokens.authenticateClient(credentials[0], credentials[1]);
        String clientId = credentials[0];
        String grantType = form.getOrDefault("grant_type", "");
        PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_ISSUE).kv("grantType", grantType).kv("clientId", clientId)
                .info("Token request from client '{}' (grant_type={})", clientId, grantType);
        return switch (grantType) {
            case "authorization_code" -> tokens.redeemAuthorizationCode(clientId, client, form.get("code"),
                    form.get("code_verifier"), form.get("redirect_uri"));
            case "client_credentials" -> tokens.clientCredentials(clientId, client, form.get("scope"),
                    form.get("audience"));
            case PoppyScopes.GRANT_TOKEN_EXCHANGE -> tokens.exchange(clientId, client, form.get("subject_token"),
                    form.get("subject_token_type"), form.get("audience"), form.get("scope"));
            default -> throw new OAuthException("unsupported_grant_type", grantType);
        };
    }

    @GetMapping("/userinfo")
    public Map<String, Object> userinfo(@AuthenticationPrincipal Jwt jwt) {
        PoppyAuthProperties.DemoUser user = properties.demoUser();
        if (!user.subject().equals(jwt.getSubject())) {
            throw new OAuthException("invalid_token", "unknown subject", HttpStatus.UNAUTHORIZED);
        }
        return Map.of("sub", user.subject(), "name", user.name(), "email", user.email());
    }

    @ExceptionHandler(OAuthException.class)
    public ResponseEntity<Map<String, String>> oauthError(OAuthException e) {
        PoppyLog.of(log, PoppyPhase.AUTH_TOKEN_ISSUE).kv("error", e.error())
                .warn("OAuth error {}: {}", e.error(), e.getMessage());
        return ResponseEntity.status(e.status()).body(Map.of("error", e.error(), "error_description", e.getMessage()));
    }

    private static String[] basicCredentials(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            throw new OAuthException("invalid_client", "client_secret_basic authentication required",
                    HttpStatus.UNAUTHORIZED);
        }
        String decoded = new String(Base64.getDecoder().decode(authorization.substring(6).trim()), StandardCharsets.UTF_8);
        int colon = decoded.indexOf(':');
        if (colon < 0) {
            throw new OAuthException("invalid_client", "malformed basic credentials", HttpStatus.UNAUTHORIZED);
        }
        return new String[]{decoded.substring(0, colon), decoded.substring(colon + 1)};
    }
}

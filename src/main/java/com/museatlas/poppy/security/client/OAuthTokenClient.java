package com.museatlas.poppy.security.client;

import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.security.PoppyScopes;
import com.museatlas.poppy.security.TokenResponse;
import com.museatlas.poppy.transport.PoppyEndpoints;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/** Generic OAuth 2.0 token-endpoint client (client_secret_basic) used by every simulated system. */
@Component
public class OAuthTokenClient {

    private final RestClient http;
    private final PoppyEndpoints endpoints;

    public OAuthTokenClient(RestClient poppyRestClient, PoppyEndpoints endpoints) {
        this.http = poppyRestClient;
        this.endpoints = endpoints;
    }

    public TokenResponse clientCredentials(String clientId, String secret, String scope, String audience) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("scope", scope);
        form.add("audience", audience);
        return post(clientId, secret, form);
    }

    public TokenResponse authorizationCode(String clientId, String secret, String code, String verifier,
                                           String redirectUri) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("code_verifier", verifier);
        form.add("redirect_uri", redirectUri);
        return post(clientId, secret, form);
    }

    /** RFC 8693 token exchange; {@code audience} acts as the RFC 8707 resource indicator. */
    public TokenResponse exchange(String clientId, String secret, String subjectToken, String audience, String scope) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", PoppyScopes.GRANT_TOKEN_EXCHANGE);
        form.add("subject_token", subjectToken);
        form.add("subject_token_type", PoppyScopes.TOKEN_TYPE_ACCESS);
        form.add("requested_token_type", PoppyScopes.TOKEN_TYPE_ACCESS);
        form.add("audience", audience);
        form.add("scope", scope);
        return post(clientId, secret, form);
    }

    /** Every token call is attributed to the IdP hop, whatever downstream system it is for. */
    private TokenResponse post(String clientId, String secret, MultiValueMap<String, String> form) {
        try (var hop = TraceContext.route(TraceContext.sourceAgent(), "poppy-idp",
                TraceContext.currentPhase(PoppyPhase.AUTH_TOKEN_ISSUE))) {
            return send(clientId, secret, form);
        }
    }

    private TokenResponse send(String clientId, String secret, MultiValueMap<String, String> form) {
        return http.post()
                .uri(endpoints.url("/oauth2/token"))
                .headers(h -> h.setBasicAuth(clientId, secret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(TokenResponse.class);
    }
}

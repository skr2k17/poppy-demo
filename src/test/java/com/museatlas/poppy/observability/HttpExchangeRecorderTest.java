package com.museatlas.poppy.observability;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The recorded copies are served by the open /api surface, so nothing replayable may survive in them. */
class HttpExchangeRecorderTest {

    private static final String JWT = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1c2VyOmFsZXgifQ.c2lnbmF0dXJlLWJ5dGVzLWhlcmU";

    @Test
    void jwtSignaturesAreHiddenButClaimsStayReadable() {
        String masked = HttpExchangeRecorder.maskText("{\"access_token\":\"" + JWT + "\"}");
        assertThat(masked).doesNotContain("c2lnbmF0dXJlLWJ5dGVzLWhlcmU")
                .contains("eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1c2VyOmFsZXgifQ." + HttpExchangeRecorder.HIDDEN_SIGNATURE);
    }

    @Test
    void basicCredentialsKeepTheClientIdOnly() {
        String header = "Basic " + Base64.getEncoder().encodeToString("muse-atlas:muse-atlas-secret".getBytes(StandardCharsets.UTF_8));
        String masked = HttpExchangeRecorder.maskHeader(HttpHeaders.AUTHORIZATION, header);
        assertThat(masked).contains("muse-atlas:").doesNotContain("muse-atlas-secret")
                .doesNotContain(header.substring(6));
    }

    @Test
    void formSecretsAndSubjectTokensAreMasked() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        String form = "grant_type=client_credentials&client_secret=orion-secret&subject_token=" + JWT;
        HttpExchangeRecorder.Message message = HttpExchangeRecorder.message(headers,
                form.getBytes(StandardCharsets.UTF_8));
        assertThat(message.body()).doesNotContain("orion-secret").doesNotContain("c2lnbmF0dXJlLWJ5dGVzLWhlcmU")
                .contains("client_secret=" + HttpExchangeRecorder.HIDDEN_SECRET);
        assertThat(message.bodyBytes()).isEqualTo(form.length());
    }

    @Test
    void cookiesAreParsedFromBothDirections() {
        HttpHeaders request = new HttpHeaders();
        request.add(HttpHeaders.COOKIE, "a=1; b=2");
        HttpHeaders response = new HttpHeaders();
        response.add(HttpHeaders.SET_COOKIE, "sid=xyz; Path=/; HttpOnly");
        List<HttpExchangeRecorder.Cookie> cookies = HttpExchangeRecorder.cookies(request, response);
        assertThat(cookies).extracting(HttpExchangeRecorder.Cookie::direction, HttpExchangeRecorder.Cookie::name)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("sent", "a"),
                        org.assertj.core.groups.Tuple.tuple("sent", "b"),
                        org.assertj.core.groups.Tuple.tuple("set", "sid"));
        assertThat(cookies.get(2).attributes()).isEqualTo("Path=/; HttpOnly");
    }
}

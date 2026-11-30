package com.museatlas.poppy.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@ConfigurationProperties("poppy.auth")
public record PoppyAuthProperties(
        String issuer,
        Duration accessTokenTtl,
        Duration exchangedTokenTtl,
        DemoUser demoUser,
        Map<String, Client> clients) {

    /** The (simulated) human principal on whose behalf Muse Atlas acts. */
    public record DemoUser(String subject, String name, String email) {
    }

    public record Client(String secret, String redirectUri, List<String> grantTypes,
                         List<String> scopes, List<String> audiences) {
    }
}

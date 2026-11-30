package com.museatlas.poppy.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

import static com.museatlas.poppy.security.PoppyScopes.MCP_SAMPLING_CALLBACK;
import static com.museatlas.poppy.security.PoppyScopes.WEB_INTERACT;

/**
 * One OAuth 2.0 resource-server configuration protects every simulated system in the process.
 *
 * <p>Coarse scope rules live here; fine-grained, per-operation checks (MCP JSON-RPC method scopes,
 * A2A operation scopes) and audience binding are enforced in the handlers through {@link AudienceGuard},
 * because a single JSON-RPC endpoint multiplexes many operations.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    JwtDecoder jwtDecoder(PoppyKeyService keys, PoppyAuthProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(keys.publicKey()).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.issuer()));
        return decoder;
    }

    @Bean
    SecurityFilterChain poppySecurity(HttpSecurity http, JwtDecoder decoder) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)   // stateless bearer-token APIs; the website uses its own form token
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // Identity provider + discovery documents
                        .requestMatchers("/.well-known/**", "/oauth2/**", "/error").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                        // Demo control & trace inspection API (local demo only)
                        .requestMatchers("/api/**").permitAll()
                        // Visual simulator UI (static files)
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/ui/**").permitAll()
                        // Website: public reads, authenticated agent interaction
                        .requestMatchers(HttpMethod.GET, "/sites/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/sites/lisbon-museums/reserve").hasAuthority("SCOPE_" + WEB_INTERACT)
                        // Peer agent: public agent card, authenticated channel
                        .requestMatchers("/peers/orion/.well-known/**").permitAll()
                        .requestMatchers("/peers/orion/a2a/**").authenticated()
                        // MCP server (method-level scopes checked per JSON-RPC call)
                        .requestMatchers("/mcp", "/mcp/**").authenticated()
                        // Muse Atlas callback surface for MCP sampling
                        .requestMatchers("/agents/muse-atlas/mcp/sampling").hasAuthority("SCOPE_" + MCP_SAMPLING_CALLBACK)
                        .requestMatchers("/userinfo").hasAuthority("SCOPE_openid")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt
                        .decoder(decoder)
                        .jwtAuthenticationConverter(new LoggingJwtAuthenticationConverter())));
        return http.build();
    }
}

package com.museatlas.poppy.transport;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
public class TransportConfig {

    /**
     * Shared HTTP transport for all outbound POPPY traffic (agent → IdP, MCP, website, peer;
     * MCP server → agent callbacks). Redirects are not followed so OAuth redirects are observable.
     */
    @Bean
    RestClient poppyRestClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(15));
        return RestClient.builder()
                .requestFactory(factory)
                .requestInterceptor(new PoppyClientInterceptor())
                .build();
    }
}

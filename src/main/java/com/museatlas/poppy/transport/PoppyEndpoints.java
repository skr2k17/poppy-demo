package com.museatlas.poppy.transport;

import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

/**
 * Resolves loopback URLs for the simulated systems once the embedded server knows its port
 * (works with {@code server.port=0} in tests).
 */
@Component
public class PoppyEndpoints implements ApplicationListener<WebServerInitializedEvent> {

    private volatile String baseUrl = "http://localhost:8080";

    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
        this.baseUrl = "http://localhost:" + event.getWebServer().getPort();
    }

    public String baseUrl() {
        return baseUrl;
    }

    public String url(String path) {
        return baseUrl + path;
    }

    // Well-known locations of the simulated systems
    public String mcpEndpoint() {
        return url("/mcp");
    }

    public String museumSiteBase() {
        return url("/sites/lisbon-museums");
    }

    public String orionBase() {
        return url("/peers/orion");
    }

    public String samplingCallback() {
        return url("/agents/muse-atlas/mcp/sampling");
    }
}

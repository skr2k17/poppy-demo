package com.museatlas.poppy.web.client;

import com.museatlas.poppy.protocol.web.AgentAccessPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WebPolicyTest {

    private final WebBrowsingEngine engine = new WebBrowsingEngine(null, null);
    private final AgentAccessPolicy policy = new AgentAccessPolicy("site", "1.0", true,
            List.of("/", "/museums/*", "/reserve"), List.of("/admin", "/members/*"), 0, 30, List.of(),
            new AgentAccessPolicy.Interaction(true, "aud", List.of(), List.of()), Map.of());
    private final String base = "http://localhost:8080/sites/lisbon-museums";

    @Test
    void appliesAllowDisallowAndOffSiteRules() {
        assertThat(engine.decide(policy, base, base + "/")).isEqualTo("ALLOWED");
        assertThat(engine.decide(policy, base, base + "/museums/farol-da-luz")).isEqualTo("ALLOWED");
        assertThat(engine.decide(policy, base, base + "/museums/a/b")).isEqualTo("DISALLOWED");
        assertThat(engine.decide(policy, base, base + "/admin")).isEqualTo("DISALLOWED");
        assertThat(engine.decide(policy, base, base + "/admin/users")).isEqualTo("DISALLOWED");
        assertThat(engine.decide(policy, base, base + "/members/lounge")).isEqualTo("DISALLOWED");
        assertThat(engine.decide(policy, base, base + "/unlisted")).isEqualTo("DISALLOWED");
        assertThat(engine.decide(policy, base, "https://partners.example.org/tours")).isEqualTo("OFF_SITE");
    }
}

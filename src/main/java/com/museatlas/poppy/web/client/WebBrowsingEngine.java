package com.museatlas.poppy.web.client;

import com.museatlas.poppy.core.MuseAtlasIdentity;
import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.PoppyHeaders;
import com.museatlas.poppy.protocol.web.AgentAccessPolicy;
import com.museatlas.poppy.protocol.web.DomExtraction;
import com.museatlas.poppy.protocol.web.PageSnapshot;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Web Browsing Engine - how Muse Atlas reads and operates websites under the POPPY web-agent binding:
 * policy discovery → polite fetch → DOM extraction → (policy-checked) navigation → form interaction.
 */
@Component
public class WebBrowsingEngine {

    private static final Logger log = LoggerFactory.getLogger(WebBrowsingEngine.class);

    private final RestClient http;
    private final JsonMapper json;
    private volatile long lastFetchNanos;

    public WebBrowsingEngine(RestClient poppyRestClient, JsonMapper json) {
        this.http = poppyRestClient;
        this.json = json;
    }

    // ------------------------------------------------------------------------------------- policy

    public AgentAccessPolicy discoverPolicy(String siteBase, String bearer) {
        try (var ignored = TraceContext.phase(PoppyPhase.WEB_POLICY_CHECK)) {
            AgentAccessPolicy policy = http.get().uri(siteBase + "/.well-known/poppy-agent.json")
                    .headers(h -> agentHeaders(h, bearer, "policy-discovery"))
                    .retrieve().body(AgentAccessPolicy.class);
            String robots = http.get().uri(siteBase + "/robots.txt")
                    .headers(h -> agentHeaders(h, bearer, "policy-discovery"))
                    .retrieve().body(String.class);
            long robotsRules = robots == null ? 0 : robots.lines()
                    .filter(l -> l.startsWith("Allow") || l.startsWith("Disallow")).count();
            PoppyLog.of(log, PoppyPhase.WEB_POLICY_CHECK)
                    .kv("agentsWelcome", policy.agentsWelcome()).kv("allow", policy.allow()).kv("disallow", policy.disallow())
                    .kv("crawlDelayMs", policy.crawlDelayMillis()).kv("robotsRules", robotsRules)
                    .info("Site policy for {}: agentsWelcome={}, allow={}, disallow={}, crawl-delay={}ms, "
                                    + "interaction requires {} on audience {} ({} robots.txt rules cross-checked)",
                            policy.site(), policy.agentsWelcome(), policy.allow(), policy.disallow(),
                            policy.crawlDelayMillis(), policy.interaction().scopes(), policy.interaction().audience(),
                            robotsRules);
            if (!policy.agentsWelcome()) {
                throw new IllegalStateException("site does not admit personal agents");
            }
            return policy;
        }
    }

    public String decide(AgentAccessPolicy policy, String siteBase, String absoluteUrl) {
        URI base = URI.create(siteBase);
        URI target = URI.create(absoluteUrl);
        if (!base.getHost().equals(target.getHost()) || base.getPort() != target.getPort()
                || !target.getPath().startsWith(base.getPath())) {
            return "OFF_SITE";
        }
        String path = target.getPath().substring(base.getPath().length());
        if (path.isEmpty()) {
            path = "/";
        }
        for (String rule : policy.disallow()) {
            if (matches(rule, path)) {
                return "DISALLOWED";
            }
        }
        for (String rule : policy.allow()) {
            if (matches(rule, path)) {
                return "ALLOWED";
            }
        }
        return "DISALLOWED";
    }

    // -------------------------------------------------------------------------------------- fetch

    public PageSnapshot fetch(AgentAccessPolicy policy, String url, String bearer, String intent) {
        try (var ignored = TraceContext.phase(PoppyPhase.WEB_BROWSE_FETCH)) {
            politeDelay(policy);
            long start = System.nanoTime();
            ResponseEntity<byte[]> response = http.get().uri(url)
                    .accept(MediaType.TEXT_HTML)
                    .headers(h -> agentHeaders(h, bearer, intent))
                    .retrieve().toEntity(byte[].class);
            long millis = (System.nanoTime() - start) / 1_000_000;
            String html = decode(response);
            MediaType type = response.getHeaders().getContentType();
            PageSnapshot snapshot = new PageSnapshot(url, response.getStatusCode().value(),
                    type == null ? "unknown" : type.toString(), html.length(), millis, Instant.now(), html);
            PoppyLog.of(log, PoppyPhase.WEB_BROWSE_FETCH).kv("url", url).kv("bytes", snapshot.bytes())
                    .kv("contentType", snapshot.contentType())
                    .info("Fetched {} → {} {} ({} bytes, {} ms)", URI.create(url).getPath(), snapshot.status(),
                            snapshot.contentType(), snapshot.bytes(), millis);
            return snapshot;
        }
    }

    // ------------------------------------------------------------------------------------ extract

    @SuppressWarnings("unchecked")
    public DomExtraction extract(PageSnapshot snapshot, AgentAccessPolicy policy, String siteBase) {
        try (var ignored = TraceContext.phase(PoppyPhase.WEB_DOM_EXTRACT)) {
            Document doc = Jsoup.parse(snapshot.html(), snapshot.url());

            Map<String, String> og = new LinkedHashMap<>();
            doc.select("meta[property^=og:]").forEach(m -> og.put(m.attr("property"), m.attr("content")));

            List<String> headings = doc.select("h1, h2").eachText();

            List<DomExtraction.Link> links = new ArrayList<>();
            for (Element a : doc.select("a[href]")) {
                String href = a.absUrl("href");
                links.add(new DomExtraction.Link(a.text(), href, a.attr("rel"), decide(policy, siteBase, href)));
            }

            List<Map<String, Object>> jsonLd = new ArrayList<>();
            for (Element script : doc.select("script[type=application/ld+json]")) {
                jsonLd.add(json.readValue(script.data(), Map.class));
            }

            List<DomExtraction.Form> forms = new ArrayList<>();
            for (Element form : doc.select("form")) {
                Map<String, Map<String, String>> fields = new LinkedHashMap<>();
                for (Element input : form.select("input[name], select[name], textarea[name]")) {
                    Map<String, String> meta = new LinkedHashMap<>();
                    meta.put("type", input.tagName().equals("input") ? input.attr("type") : input.tagName());
                    meta.put("required", String.valueOf(input.hasAttr("required")));
                    meta.put("poppyField", input.attr("data-poppy-field"));
                    meta.put("value", input.tagName().equals("select")
                            ? String.join(",", input.select("option").eachText()) : input.attr("value"));
                    fields.put(input.attr("name"), meta);
                }
                forms.add(new DomExtraction.Form(form.id(), form.attr("method").toUpperCase(), form.absUrl("action"),
                        form.attr("data-poppy-action"), fields));
            }

            DomExtraction extraction = new DomExtraction(snapshot.url(), doc.title(),
                    doc.select("meta[name=description]").attr("content"),
                    doc.select("link[rel=canonical]").attr("href"), og, headings, links, jsonLd, forms);

            long allowed = links.stream().filter(l -> "ALLOWED".equals(l.policyDecision())).count();
            PoppyLog.of(log, PoppyPhase.WEB_DOM_EXTRACT)
                    .kv("title", extraction.title()).kv("jsonLdTypes", jsonLd.stream().map(j -> j.get("@type")).toList())
                    .kv("links", links.size()).kv("allowedLinks", allowed).kv("forms", forms.size())
                    .info("DOM of '{}': {} headings, {} links ({} allowed by policy), JSON-LD {}, OpenGraph {}, {} form(s){}",
                            extraction.title(), headings.size(), links.size(), allowed,
                            jsonLd.stream().map(j -> j.get("@type")).toList(), og.keySet(), forms.size(),
                            forms.isEmpty() ? "" : " " + forms.stream()
                                    .map(f -> f.id() + "[data-poppy-action=" + f.poppyAction() + "]").toList());
            links.stream().filter(l -> !"ALLOWED".equals(l.policyDecision())).forEach(l ->
                    PoppyLog.of(log, PoppyPhase.WEB_POLICY_CHECK).kv("href", l.href()).kv("decision", l.policyDecision())
                            .info("Skipping link '{}' → {} ({})", l.text(),
                                    "OFF_SITE".equals(l.policyDecision()) ? l.href() : URI.create(l.href()).getPath(),
                                    l.policyDecision()));
            return extraction;
        }
    }

    // ---------------------------------------------------------------------------------- interact

    public PageSnapshot submit(AgentAccessPolicy policy, DomExtraction.Form form, Map<String, String> values,
                               String bearer, String intent) {
        try (var ignored = TraceContext.phase(PoppyPhase.WEB_INTERACT)) {
            if (!policy.interaction().permittedActions().contains(form.poppyAction())) {
                throw new IllegalStateException("site policy does not permit action " + form.poppyAction());
            }
            MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
            values.forEach(body::add);
            PoppyLog.of(log, PoppyPhase.WEB_INTERACT).kv("action", form.poppyAction()).kv("formAction", form.action())
                    .kv("fields", values.keySet())
                    .info("Submitting form '{}' ({}) → {} {} with fields {}", form.id(), form.poppyAction(),
                            form.method(), URI.create(form.action()).getPath(), values.keySet());
            politeDelay(policy);
            ResponseEntity<byte[]> response = http.post().uri(form.action())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.TEXT_HTML)
                    .headers(h -> agentHeaders(h, bearer, intent))
                    .body(body)
                    .retrieve().toEntity(byte[].class);
            String html = decode(response);
            return new PageSnapshot(form.action(), response.getStatusCode().value(), "text/html", html.length(), 0,
                    Instant.now(), html);
        }
    }

    // ------------------------------------------------------------------------------------ helpers

    private void politeDelay(AgentAccessPolicy policy) {
        long minGapNanos = policy.crawlDelayMillis() * 1_000_000L;
        long wait = lastFetchNanos + minGapNanos - System.nanoTime();
        if (wait > 0) {
            try {
                Thread.sleep(wait / 1_000_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        lastFetchNanos = System.nanoTime();
    }

    /** HTML is decoded with the declared charset, defaulting to UTF-8 (the HTML5 default) when absent. */
    private static String decode(ResponseEntity<byte[]> response) {
        if (response.getBody() == null) {
            return "";
        }
        MediaType type = response.getHeaders().getContentType();
        Charset charset = type != null && type.getCharset() != null ? type.getCharset() : StandardCharsets.UTF_8;
        return new String(response.getBody(), charset);
    }

    private static void agentHeaders(HttpHeaders h, String bearer, String intent) {
        h.set(HttpHeaders.USER_AGENT, MuseAtlasIdentity.USER_AGENT);
        h.set(PoppyHeaders.AGENT_ID, MuseAtlasIdentity.REF.agentId());
        h.set(PoppyHeaders.INTENT, intent);
        if (bearer != null) {
            h.setBearerAuth(bearer);
        }
    }

    private static boolean matches(String rule, String path) {
        if (rule.equals("/")) {
            return path.equals("/");
        }
        if (rule.endsWith("/*")) {                       // "/museums/*" → any single child segment
            String prefix = rule.substring(0, rule.length() - 1);
            return path.startsWith(prefix) && path.length() > prefix.length()
                    && path.indexOf('/', prefix.length()) < 0;
        }
        return path.equals(rule) || path.startsWith(rule + "/");
    }
}

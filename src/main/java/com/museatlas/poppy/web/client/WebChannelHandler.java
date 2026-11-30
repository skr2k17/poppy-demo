package com.museatlas.poppy.web.client;

import com.museatlas.poppy.core.AgentIntent;
import com.museatlas.poppy.core.AgentSession;
import com.museatlas.poppy.core.CapabilityNegotiator;
import com.museatlas.poppy.core.Channel;
import com.museatlas.poppy.core.ChannelHandler;
import com.museatlas.poppy.core.IntentOutcome;
import com.museatlas.poppy.core.MuseAtlasIdentity;
import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.observability.TraceContext;
import com.museatlas.poppy.protocol.web.AgentAccessPolicy;
import com.museatlas.poppy.protocol.web.DomExtraction;
import com.museatlas.poppy.protocol.web.PageSnapshot;
import com.museatlas.poppy.security.PoppyScopes;
import com.museatlas.poppy.security.client.AgentCredentialManager;
import com.museatlas.poppy.security.client.UserGrant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Fulfils WEB-channel intents: the full Agent → Website flow. */
@Component
public class WebChannelHandler implements ChannelHandler {

    private static final Logger log = LoggerFactory.getLogger(WebChannelHandler.class);
    private static final String TARGET = "lisbon-museums.example";

    private final WebBrowsingEngine browser;
    private final AgentCredentialManager credentials;
    private final CapabilityNegotiator negotiator;

    public WebChannelHandler(WebBrowsingEngine browser, AgentCredentialManager credentials,
                             CapabilityNegotiator negotiator) {
        this.browser = browser;
        this.credentials = credentials;
        this.negotiator = negotiator;
    }

    @Override
    public Channel channel() {
        return Channel.WEB;
    }

    @Override
    @SuppressWarnings("unchecked")
    public IntentOutcome handle(AgentSession session, AgentIntent intent) {
        List<String> steps = new ArrayList<>();
        String siteBase = intent.param("siteBase");

        try (var hop = TraceContext.route(MuseAtlasIdentity.SHORT_NAME, TARGET, PoppyPhase.AUTH_TOKEN_EXCHANGE)) {
            String token = credentials.delegatedToken(session, PoppyScopes.AUD_WEBSITE,
                    List.of(PoppyScopes.WEB_BROWSE, PoppyScopes.WEB_INTERACT));
            steps.add("token-exchange aud=" + PoppyScopes.AUD_WEBSITE);

            // 1. Policy discovery + feature negotiation
            AgentAccessPolicy policy = browser.discoverPolicy(siteBase, token);
            List<String> siteFeatures = new ArrayList<>();
            policy.structuredData().forEach(s -> siteFeatures.add(switch (s) {
                case "application/ld+json" -> "structured-data:json-ld";
                case "opengraph" -> "open-graph";
                default -> s;
            }));
            if (!policy.interaction().permittedActions().isEmpty()) {
                siteFeatures.add("agent-forms");
            }
            if (policy.interaction().requiresAuthentication()) {
                siteFeatures.add("bearer-auth");
            }
            try (var p = TraceContext.phase(PoppyPhase.CAPABILITY_NEGOTIATION)) {
                negotiator.negotiate(session, TARGET, MuseAtlasIdentity.WEB_FEATURES, siteFeatures,
                        List.of("structured-data:json-ld", "agent-forms"));
            }
            steps.add("policy discovered + features negotiated");

            // 2. Landing page
            PageSnapshot home = browser.fetch(policy, siteBase + "/", token, "research:museums");
            DomExtraction homeDom = browser.extract(home, policy, siteBase);
            steps.add("fetch+extract home (" + homeDom.links().size() + " links)");

            // 3. Navigate to each museum page permitted by policy
            List<Map<String, Object>> candidates = new ArrayList<>();
            Map<String, DomExtraction> pages = new LinkedHashMap<>();
            for (DomExtraction.Link link : homeDom.links()) {
                if (!"ALLOWED".equals(link.policyDecision()) || !link.href().contains("/museums/")) {
                    continue;
                }
                try (var p = TraceContext.phase(PoppyPhase.WEB_NAVIGATE)) {
                    PoppyLog.of(log, PoppyPhase.WEB_NAVIGATE).kv("href", link.href())
                            .info("Navigating to '{}'", link.text());
                }
                DomExtraction page = browser.extract(browser.fetch(policy, link.href(), token, "research:museums"),
                        policy, siteBase);
                page.jsonLd().stream().filter(j -> "Museum".equals(j.get("@type"))).findFirst().ifPresent(museum -> {
                    Map<String, Object> rating = (Map<String, Object>) museum.get("aggregateRating");
                    Map<String, Object> address = (Map<String, Object>) museum.get("address");
                    Map<String, Object> candidate = new LinkedHashMap<>();
                    candidate.put("name", museum.get("name"));
                    candidate.put("rating", ((Number) rating.get("ratingValue")).doubleValue());
                    candidate.put("reviews", rating.get("reviewCount"));
                    candidate.put("street", address.get("streetAddress"));
                    candidate.put("district", address.get("addressRegion"));
                    candidate.put("hours", museum.get("openingHours"));
                    candidate.put("url", page.url());
                    candidates.add(candidate);
                    pages.put(page.url(), page);
                });
            }
            steps.add("navigated " + candidates.size() + " museum pages");

            // 4. Metadata ingestion + selection
            if (candidates.isEmpty()) {
                throw new IllegalStateException("no museum pages are permitted by the site's agent policy");
            }
            candidates.sort(Comparator.comparingDouble((Map<String, Object> c) -> (Double) c.get("rating")).reversed());
            Map<String, Object> selected = candidates.getFirst();
            try (var p = TraceContext.phase(PoppyPhase.WEB_METADATA_INGEST)) {
                candidates.forEach(c -> PoppyLog.of(log, PoppyPhase.WEB_METADATA_INGEST).kv("museum", c.get("name"))
                        .kv("rating", c.get("rating"))
                        .info("  candidate {} ★{} ({} reviews) - {}, {}", c.get("name"), c.get("rating"),
                                c.get("reviews"), c.get("district"), c.get("hours")));
                session.remember("museum.candidates", candidates, TARGET + " JSON-LD");
                session.remember("museum.selected", selected, TARGET + " JSON-LD (highest-rated)");
                PoppyLog.of(log, PoppyPhase.WEB_METADATA_INGEST).kv("selected", selected.get("name"))
                        .info("Selected '{}' (★{}, highest rated) and ingested schema.org/Museum metadata into session context",
                                selected.get("name"), selected.get("rating"));
            }
            steps.add("selected " + selected.get("name"));

            // 5. Form interaction - fill by semantic data-poppy-field hints
            DomExtraction page = pages.get(String.valueOf(selected.get("url")));
            DomExtraction.Form form = page.forms().stream()
                    .filter(f -> "reserve-ticket".equals(f.poppyAction())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("no reserve-ticket form"));
            Map<String, Object> preferences = session.recall("traveler.preferences");
            String slot = preferences == null ? intent.param("slot")
                    : String.valueOf(preferences.getOrDefault("preferredMuseumSlot", intent.param("slot")));
            Map<String, String> values = fillForm(form, session.userGrant(), intent.param("visitDate"), slot,
                    intent.param("visitors"));
            PageSnapshot confirmation = browser.submit(policy, form, values, token, "transaction:reserve-ticket");
            DomExtraction confirmationDom = browser.extract(confirmation, policy, siteBase);
            Map<String, Object> reservation = confirmationDom.jsonLd().stream()
                    .filter(j -> "Reservation".equals(j.get("@type"))).findFirst()
                    .orElseThrow(() -> new IllegalStateException("no Reservation in confirmation page"));
            try (var p = TraceContext.phase(PoppyPhase.WEB_METADATA_INGEST)) {
                session.remember("museum.ticket", reservation, TARGET + " schema.org/Reservation");
                PoppyLog.of(log, PoppyPhase.WEB_INTERACT).kv("reservation", reservation.get("reservationNumber"))
                        .kv("status", reservation.get("reservationStatus"))
                        .info("Booking confirmed: {} at {} ({}) - ingested schema.org/Reservation",
                                reservation.get("reservationNumber"), reservation.get("startTime"),
                                reservation.get("reservationStatus"));
            }
            steps.add("form submitted, reservation " + reservation.get("reservationNumber"));

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("museum", selected.get("name"));
            data.put("rating", selected.get("rating"));
            data.put("reservation", reservation.get("reservationNumber"));
            data.put("startTime", reservation.get("startTime"));
            return new IntentOutcome(intent.id(), true, "Museum selected and timed-entry booked via web", steps, data);
        }
    }

    private Map<String, String> fillForm(DomExtraction.Form form, UserGrant user, String date, String slot,
                                         String visitors) {
        Map<String, String> values = new LinkedHashMap<>();
        List<String> disclosed = new ArrayList<>();
        form.fields().forEach((name, meta) -> {
            String hint = meta.get("poppyField");
            String value = switch (hint == null ? "" : hint) {
                case "visit.date" -> date;
                case "visit.slot" -> slot;
                case "party.size" -> visitors;
                case "user.name" -> { disclosed.add("user.name"); yield user.name(); }
                case "user.email" -> { disclosed.add("user.email"); yield user.email(); }
                default -> "hidden".equals(meta.get("type")) ? meta.get("value") : null;
            };
            if (value != null) {
                values.put(name, value);
            }
        });
        PoppyLog.of(log, PoppyPhase.WEB_INTERACT).kv("disclosed", disclosed)
                .info("Form filled from semantic hints; personal data disclosed under consented scopes (profile, email): {}",
                        disclosed);
        return values;
    }
}

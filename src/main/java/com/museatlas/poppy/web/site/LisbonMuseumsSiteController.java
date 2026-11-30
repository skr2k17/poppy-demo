package com.museatlas.poppy.web.site;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import com.museatlas.poppy.protocol.PoppyHeaders;
import com.museatlas.poppy.protocol.web.AgentAccessPolicy;
import com.museatlas.poppy.security.AudienceGuard;
import com.museatlas.poppy.security.PoppyScopes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Simulated website "lisbon-museums.example" (fictional data).
 *
 * <p>POPPY web-agent features it demonstrates:
 * <ul>
 *   <li>{@code /.well-known/poppy-agent.json} access policy alongside robots.txt</li>
 *   <li>schema.org JSON-LD + OpenGraph metadata for machine extraction</li>
 *   <li>agent-operable forms annotated with {@code data-poppy-action} / {@code data-poppy-field}</li>
 *   <li>OAuth-protected interaction (audience + {@code web:interact} scope) with a per-render form token</li>
 * </ul>
 */
@RestController
@RequestMapping("/sites/lisbon-museums")
public class LisbonMuseumsSiteController {

    private static final Logger log = LoggerFactory.getLogger(LisbonMuseumsSiteController.class);
    private static final String BASE = "/sites/lisbon-museums";
    private static final MediaType HTML_UTF8 = new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8);

    record Museum(String slug, String name, String tagline, double rating, int reviews, String street,
                  String district, String hours, List<String> exhibitions) {
    }

    private static final List<Museum> MUSEUMS = List.of(
            new Museum("azulejo-atlantico", "Museu do Azulejo Atlântico",
                    "Five centuries of glazed tile art in a restored convent", 4.8, 2140,
                    "Rua das Janelas Azuis 12", "Alfama", "Tu-Su 10:00-18:00",
                    List.of("Blue & White: 1600-1750", "Contemporary Tile Futures")),
            new Museum("casa-das-mares", "Casa das Marés Contemporary",
                    "Riverside contemporary art and installation", 4.5, 1312,
                    "Avenida do Rio 88", "Belém", "We-Mo 11:00-19:00",
                    List.of("Tidal Light", "Atlantic Archives")),
            new Museum("farol-da-luz", "Farol da Luz Maritime Museum",
                    "Navigation, lighthouses and the age of sail", 4.6, 980,
                    "Largo do Farol 3", "Belém", "Tu-Su 09:30-17:30",
                    List.of("Instruments of the Sea", "Charting the Unknown")));

    private final Map<String, FormToken> formTokens = new ConcurrentHashMap<>();

    private record FormToken(String museum, Instant expiresAt) {
    }

    // --------------------------------------------------------------------------------------- policy

    @GetMapping(value = "/.well-known/poppy-agent.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public AgentAccessPolicy policy(@RequestHeader(value = PoppyHeaders.AGENT_ID, required = false) String agent) {
        PoppyLog.of(log, PoppyPhase.WEB_POLICY_CHECK).kv("agent", agent)
                .info("⇐ serving POPPY agent access policy to {}", agent);
        return new AgentAccessPolicy(PoppyScopes.AUD_WEBSITE, "1.0", true,
                List.of("/", "/museums/*", "/reserve"),
                List.of("/admin", "/members/*"),
                150, 30,
                List.of("application/ld+json", "opengraph"),
                new AgentAccessPolicy.Interaction(true, PoppyScopes.AUD_WEBSITE,
                        List.of(PoppyScopes.WEB_INTERACT), List.of("reserve-ticket")),
                Map.of("agents", "agents@lisbon-museums.example"));
    }

    @GetMapping(value = "/robots.txt", produces = MediaType.TEXT_PLAIN_VALUE)
    public String robots() {
        return """
                User-agent: *
                Disallow: %1$s/admin
                Disallow: %1$s/members/

                # Personal agents: see %1$s/.well-known/poppy-agent.json
                User-agent: MuseAtlas
                Allow: %1$s/
                """.formatted(BASE);
    }

    // ---------------------------------------------------------------------------------------- pages

    @GetMapping(value = {"", "/"}, produces = MediaType.TEXT_HTML_VALUE)
    public String index(@RequestHeader(value = PoppyHeaders.INTENT, required = false) String intent) {
        logFetch("/", intent);
        String cards = MUSEUMS.stream().map(m -> """
                    <article class="museum-card" data-rating="%s">
                      <h2><a href="%s/museums/%s">%s</a></h2>
                      <p>%s · %s</p>
                    </article>""".formatted(m.rating(), BASE, m.slug(), esc(m.name()), esc(m.tagline()), m.district()))
                .collect(Collectors.joining("\n"));
        return """
                <!doctype html>
                <html lang="en">
                <head>
                  <meta charset="utf-8">
                  <title>Lisbon Museums - Official Visitor Guide</title>
                  <meta name="description" content="Opening hours, exhibitions and timed-entry tickets for Lisbon museums.">
                  <link rel="canonical" href="https://lisbon-museums.example/">
                  <meta property="og:title" content="Lisbon Museums">
                  <meta property="og:type" content="website">
                  <meta property="og:site_name" content="lisbon-museums.example">
                  <script type="application/ld+json">
                  {"@context":"https://schema.org","@type":"WebSite","name":"Lisbon Museums","url":"https://lisbon-museums.example/",
                   "potentialAction":{"@type":"ReserveAction","target":"https://lisbon-museums.example/reserve"}}
                  </script>
                </head>
                <body>
                  <nav><a href="%1$s/">Home</a> <a href="%1$s/members/lounge">Members lounge</a> <a href="%1$s/admin">Staff</a>
                       <a href="https://partners.example.org/tours" rel="sponsored">Partner tours</a></nav>
                  <h1>Discover Lisbon's museums</h1>
                  <section id="featured">
                %2$s
                  </section>
                </body>
                </html>
                """.formatted(BASE, cards);
    }

    @GetMapping(value = "/museums/{slug}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> museum(@PathVariable String slug,
                                         @RequestHeader(value = PoppyHeaders.INTENT, required = false) String intent) {
        Museum m = MUSEUMS.stream().filter(x -> x.slug().equals(slug)).findFirst().orElse(null);
        if (m == null) {
            return ResponseEntity.notFound().build();
        }
        logFetch("/museums/" + slug, intent);
        String formToken = UUID.randomUUID().toString();
        formTokens.put(formToken, new FormToken(slug, Instant.now().plusSeconds(600)));
        String exhibitions = m.exhibitions().stream().map(e -> "<li>" + esc(e) + "</li>").collect(Collectors.joining());
        String html = """
                <!doctype html>
                <html lang="en">
                <head>
                  <meta charset="utf-8">
                  <title>%2$s - Lisbon Museums</title>
                  <meta name="description" content="%3$s">
                  <link rel="canonical" href="https://lisbon-museums.example/museums/%1$s">
                  <meta property="og:title" content="%2$s">
                  <meta property="og:type" content="place">
                  <script type="application/ld+json">
                  {"@context":"https://schema.org","@type":"Museum","name":"%2$s","description":"%3$s",
                   "address":{"@type":"PostalAddress","streetAddress":"%4$s","addressLocality":"Lisbon","addressRegion":"%5$s"},
                   "openingHours":"%6$s",
                   "aggregateRating":{"@type":"AggregateRating","ratingValue":%7$s,"reviewCount":%8$d}}
                  </script>
                </head>
                <body>
                  <h1>%2$s</h1>
                  <h2>Current exhibitions</h2>
                  <ul>%9$s</ul>
                  <h2>Book timed entry</h2>
                  <form id="timed-entry" method="post" action="%10$s/reserve" data-poppy-action="reserve-ticket">
                    <input type="hidden" name="_form_token" value="%11$s">
                    <input type="hidden" name="museum" value="%1$s">
                    <label>Date <input type="date" name="visitDate" required data-poppy-field="visit.date"></label>
                    <label>Time <select name="slot" data-poppy-field="visit.slot">
                      <option>10:00</option><option>12:00</option><option>14:00</option></select></label>
                    <label>Visitors <input type="number" name="visitors" min="1" max="6" value="1" data-poppy-field="party.size"></label>
                    <label>Name <input type="text" name="contactName" required data-poppy-field="user.name"></label>
                    <label>Email <input type="email" name="contactEmail" required data-poppy-field="user.email"></label>
                    <button type="submit">Reserve</button>
                  </form>
                </body>
                </html>
                """.formatted(m.slug(), esc(m.name()), esc(m.tagline()), esc(m.street()), m.district(), m.hours(),
                m.rating(), m.reviews(), exhibitions, BASE, formToken);
        return ResponseEntity.ok().contentType(HTML_UTF8).body(html);
    }

    // ---------------------------------------------------------------------------------- interaction

    @PostMapping(value = "/reserve", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> reserve(@RequestParam Map<String, String> form, @AuthenticationPrincipal Jwt jwt,
                                          @RequestHeader(value = PoppyHeaders.INTENT, required = false) String intent) {
        AudienceGuard.requireAudience(jwt, PoppyScopes.AUD_WEBSITE);
        FormToken token = formTokens.remove(form.getOrDefault("_form_token", ""));
        if (token == null || token.expiresAt().isBefore(Instant.now()) || !token.museum().equals(form.get("museum"))) {
            PoppyLog.of(log, PoppyPhase.WEB_INTERACT).warn("✘ reservation rejected: invalid or replayed form token");
            return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body("<p>Invalid form token</p>");
        }
        Museum m = MUSEUMS.stream().filter(x -> x.slug().equals(form.get("museum"))).findFirst().orElseThrow();
        String reservation = "LM-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        PoppyLog.of(log, PoppyPhase.WEB_INTERACT).kv("reservation", reservation).kv("museum", m.slug())
                .kv("subject", jwt.getSubject()).kv("actor", AudienceGuard.actor(jwt)).kv("intent", intent)
                .info("⇐ timed-entry booked: {} for {} visitor(s) on {} {} - booked by {} on behalf of {}",
                        m.name(), form.get("visitors"), form.get("visitDate"), form.get("slot"),
                        AudienceGuard.actor(jwt), jwt.getSubject());
        String html = """
                <!doctype html>
                <html lang="en"><head><meta charset="utf-8"><title>Reservation confirmed</title>
                <script type="application/ld+json">
                {"@context":"https://schema.org","@type":"Reservation","reservationNumber":"%1$s",
                 "reservationStatus":"https://schema.org/ReservationConfirmed",
                 "underName":{"@type":"Person","name":"%2$s"},
                 "reservationFor":{"@type":"Museum","name":"%3$s","address":"%4$s, %5$s, Lisbon"},
                 "startTime":"%6$sT%7$s","partySize":%8$s,
                 "broker":{"@type":"SoftwareApplication","name":"%9$s"}}
                </script></head>
                <body><h1>Reservation %1$s confirmed</h1><p>%3$s · %6$s %7$s · %8$s visitor(s)</p></body></html>
                """.formatted(reservation, esc(form.get("contactName")), esc(m.name()), esc(m.street()), m.district(),
                form.get("visitDate"), form.get("slot"), Integer.parseInt(form.getOrDefault("visitors", "1")),
                AudienceGuard.actor(jwt));
        return ResponseEntity.ok().contentType(HTML_UTF8).body(html);
    }

    private void logFetch(String path, String intent) {
        PoppyLog.of(log, PoppyPhase.WEB_BROWSE_FETCH).kv("path", path).kv("intent", intent)
                .info("⇐ serving {} (declared Poppy-Intent: \"{}\")", path, intent);
    }

    private static String esc(String value) {
        return value == null ? "" : HtmlUtils.htmlEscape(value, "UTF-8");
    }
}

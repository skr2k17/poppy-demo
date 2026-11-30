package com.museatlas.poppy.observability;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps a copy of every HTTP exchange made through the shared POPPY transport (request line, headers,
 * body, response status, headers, body, cookies), so the simulator UI can show the wire messages behind
 * each trace event. Exchanges are linked to trace events through the {@code exchangeId} MDC attribute.
 *
 * <p>The copies are for display only and are served by the open {@code /api} surface, so anything a
 * reader could replay is masked: JWT signatures, the secret half of HTTP Basic credentials and
 * {@code client_secret} form fields. JWT headers and claims stay readable. The real traffic is unchanged.
 */
@Component
public class HttpExchangeRecorder {

    private static final int MAX_EXCHANGES = 3000;
    private static final int MAX_BODY_CHARS = 32 * 1024;
    private static final Pattern JWT = Pattern.compile("(eyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+)\\.[A-Za-z0-9_-]+");
    private static final Pattern FORM_SECRET = Pattern.compile("(?i)(client_secret=)[^&\\s]*");
    public static final String HIDDEN_SIGNATURE = "‹signature hidden›";
    public static final String HIDDEN_SECRET = "‹secret hidden›";

    private final Map<String, HttpExchange> exchanges = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, HttpExchange> eldest) {
                    return size() > MAX_EXCHANGES;
                }
            });

    public void record(HttpExchange exchange) {
        exchanges.put(exchange.id(), exchange);
    }

    public HttpExchange get(String id) {
        return exchanges.get(id);
    }

    public List<HttpExchange> forTrace(String traceId) {
        List<HttpExchange> result = new ArrayList<>();
        synchronized (exchanges) {
            exchanges.values().forEach(e -> {
                if (traceId.equals(e.traceId())) {
                    result.add(e);
                }
            });
        }
        return result;
    }

    // ------------------------------------------------------------------ building copies

    public static Message message(HttpHeaders headers, byte[] body) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        headers.forEach((name, values) -> copy.put(name, values.stream().map(v -> maskHeader(name, v)).toList()));
        MediaType type = headers.getContentType();
        int length = body == null ? 0 : body.length;
        String text;
        boolean truncated = false;
        if (length == 0) {
            text = "";
        } else if (isTextual(type)) {
            text = new String(body, StandardCharsets.UTF_8);
            if (text.length() > MAX_BODY_CHARS) {
                text = text.substring(0, MAX_BODY_CHARS);
                truncated = true;
            }
            text = maskText(text);
        } else {
            text = "‹" + length + " bytes of " + (type == null ? "binary data" : type) + "›";
        }
        return new Message(copy, text, length, truncated);
    }

    /** Cookies a request carries ({@code Cookie}) and a response sets ({@code Set-Cookie}). */
    public static List<Cookie> cookies(HttpHeaders request, HttpHeaders response) {
        List<Cookie> cookies = new ArrayList<>();
        for (String header : request.getOrEmpty(HttpHeaders.COOKIE)) {
            for (String pair : header.split(";")) {
                String[] kv = pair.trim().split("=", 2);
                if (!kv[0].isEmpty()) {
                    cookies.add(new Cookie("sent", kv[0], kv.length > 1 ? maskText(kv[1]) : "", ""));
                }
            }
        }
        if (response != null) {
            for (String header : response.getOrEmpty(HttpHeaders.SET_COOKIE)) {
                String[] parts = header.split(";", 2);
                String[] kv = parts[0].trim().split("=", 2);
                cookies.add(new Cookie("set", kv[0], kv.length > 1 ? maskText(kv[1]) : "",
                        parts.length > 1 ? parts[1].trim() : ""));
            }
        }
        return cookies;
    }

    private static boolean isTextual(MediaType type) {
        if (type == null) {
            return true;
        }
        String sub = type.getSubtype().toLowerCase(Locale.ROOT);
        return "text".equals(type.getType()) || sub.contains("json") || sub.contains("xml")
                || sub.contains("x-www-form-urlencoded") || sub.contains("javascript");
    }

    static String maskHeader(String name, String value) {
        if (HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name) && value.regionMatches(true, 0, "Basic ", 0, 6)) {
            try {
                String decoded = new String(Base64.getDecoder().decode(value.substring(6).trim()), StandardCharsets.UTF_8);
                int colon = decoded.indexOf(':');
                return "Basic ‹base64 of \"" + (colon < 0 ? decoded : decoded.substring(0, colon)) + ":" + HIDDEN_SECRET + "\"›";
            } catch (IllegalArgumentException e) {
                return "Basic " + HIDDEN_SECRET;
            }
        }
        return maskText(value);
    }

    static String maskText(String text) {
        Matcher jwt = JWT.matcher(text);
        String masked = jwt.replaceAll(m -> Matcher.quoteReplacement(m.group(1) + "." + HIDDEN_SIGNATURE));
        return FORM_SECRET.matcher(masked).replaceAll("$1" + Matcher.quoteReplacement(HIDDEN_SECRET));
    }

    // ------------------------------------------------------------------ model

    public record Message(Map<String, List<String>> headers, String body, int bodyBytes, boolean bodyTruncated) {
    }

    public record Cookie(String direction, String name, String value, String attributes) {
    }

    public record HttpExchange(String id, String parentId, String traceId, String sessionId, String caller,
                               String target, String phase, Instant startedAt, long durationMs,
                               String method, String url, Message request,
                               Integer status, String statusText, Message response,
                               List<Cookie> cookies, String error) {
    }
}

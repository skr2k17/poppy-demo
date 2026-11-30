package com.museatlas.poppy.core;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.format.TextStyle;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic stand-in for the LLM behind Muse Atlas. It is intentionally simple and
 * reproducible so the demo trace is identical on every run; swap it for a real model client
 * without touching any protocol code.
 */
@Component
public class ReasoningEngine {

    public static final String MODEL_ID = "muse-reasoner-sim-1";

    private static final Logger log = LoggerFactory.getLogger(ReasoningEngine.class);
    private static final Pattern DAYS = Pattern.compile("(\\d+)-day");
    private static final Pattern CITY = Pattern.compile("\\bto ([A-Z][a-z]+)");

    /** Goal → understood trip parameters. */
    public TripRequest understand(String goal) {
        Matcher days = DAYS.matcher(goal);
        Matcher city = CITY.matcher(goal);
        Month month = Month.MARCH;
        for (Month m : Month.values()) {
            if (goal.toLowerCase(Locale.ROOT).contains(m.getDisplayName(TextStyle.FULL, Locale.ENGLISH).toLowerCase(Locale.ROOT))) {
                month = m;
            }
        }
        LocalDate today = LocalDate.now();
        int year = today.getMonthValue() >= month.getValue() ? today.getYear() + 1 : today.getYear();
        // Museum visit on the second Thursday of the month, dinner the same evening.
        LocalDate visitDate = LocalDate.of(year, month, 1).with(TemporalAdjusters.dayOfWeekInMonth(2, DayOfWeek.THURSDAY));
        return new TripRequest(
                city.find() ? city.group(1) : "Lisbon",
                month.getDisplayName(TextStyle.FULL, Locale.ENGLISH),
                days.find() ? Integer.parseInt(days.group(1)) : 3,
                visitDate,
                2);
    }

    /** Produces a sampling completion for an MCP {@code sampling/createMessage} request. */
    public String complete(String systemPrompt, String userMessage) {
        List<String> highlights = new ArrayList<>();
        String city = "the city";
        String weather = "";
        int days = 3;
        for (String line : userMessage.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("- ")) {
                highlights.add(trimmed.substring(2));
            } else if (trimmed.startsWith("City:")) {
                city = trimmed.substring(5).trim();
            } else if (trimmed.startsWith("Days:")) {
                days = Integer.parseInt(trimmed.substring(5).trim());
            } else if (trimmed.startsWith("Weather:")) {
                weather = trimmed.substring(8).trim();
            }
        }
        StringBuilder out = new StringBuilder("%d-day cultural itinerary for %s".formatted(days, city));
        if (!weather.isEmpty()) {
            out.append(" (").append(weather).append(")");
        }
        out.append(":");
        String[] slots = {"morning", "afternoon", "evening"};
        for (int day = 0; day < days; day++) {
            out.append(" Day ").append(day + 1).append(" — ");
            List<String> parts = new ArrayList<>();
            for (int s = 0; s < slots.length; s++) {
                int index = day * slots.length + s;
                if (index < highlights.size()) {
                    parts.add(slots[s] + ": " + highlights.get(index));
                }
            }
            out.append(parts.isEmpty() ? "free exploration, miradouro sunset walk" : String.join("; ", parts)).append(".");
        }
        PoppyLog.of(log, PoppyPhase.MCP_SAMPLING).kv("model", MODEL_ID).kv("highlights", highlights.size())
                .kv("systemPromptChars", systemPrompt == null ? 0 : systemPrompt.length())
                .info("Reasoning model '{}' produced {} chars from {} highlights", MODEL_ID, out.length(), highlights.size());
        return out.toString();
    }

    public record TripRequest(String city, String month, int days, LocalDate visitDate, int partySize) {
    }
}

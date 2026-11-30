package com.museatlas.poppy.protocol.web;

import java.util.List;
import java.util.Map;

/** Structured view of a page produced by the DOM extraction stage. */
public record DomExtraction(
        String url,
        String title,
        String description,
        String canonical,
        Map<String, String> openGraph,
        List<String> headings,
        List<Link> links,
        List<Map<String, Object>> jsonLd,
        List<Form> forms) {

    /** @param policyDecision ALLOWED, DISALLOWED (by site policy) or OFF_SITE */
    public record Link(String text, String href, String rel, String policyDecision) {
    }

    /**
     * @param poppyAction value of {@code data-poppy-action}, the machine-readable purpose of the form
     * @param fields      name → field metadata (type, required, poppy semantic hint, current value)
     */
    public record Form(String id, String method, String action, String poppyAction,
                       Map<String, Map<String, String>> fields) {
    }
}

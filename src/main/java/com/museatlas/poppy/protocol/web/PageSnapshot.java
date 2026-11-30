package com.museatlas.poppy.protocol.web;

import java.time.Instant;

/** Raw result of a single page fetch. */
public record PageSnapshot(String url, int status, String contentType, int bytes, long fetchMillis,
                           Instant fetchedAt, String html) {
}

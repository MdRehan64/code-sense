package com.sce.api;

import com.sun.net.httpserver.HttpExchange;

import java.util.HashMap;
import java.util.Map;

/** Fixed-window request limit per client address. */
final class RateLimiter {
    private final int max;
    private final long windowMillis;
    private final Map<String, Integer> counts = new HashMap<>();
    private long windowStart = System.currentTimeMillis();

    RateLimiter(int max, long windowMillis) {
        this.max = max;
        this.windowMillis = windowMillis;
    }

    synchronized boolean allow(String key) {
        long now = System.currentTimeMillis();
        if (now - windowStart > windowMillis) {
            counts.clear();
            windowStart = now;
        }
        return counts.merge(key, 1, Integer::sum) <= max;
    }

    /** Behind a proxy (Render) the last X-Forwarded-For entry is the address the proxy saw. */
    static String clientKey(HttpExchange exchange) {
        String forwarded = exchange.getRequestHeaders().getFirst("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.substring(forwarded.lastIndexOf(',') + 1).trim();
        }
        return exchange.getRemoteAddress().getAddress().getHostAddress();
    }
}

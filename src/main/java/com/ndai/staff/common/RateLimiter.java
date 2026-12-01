package com.ndai.staff.common;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Fixed-window counters (AU-13). */
// ponytail: in memory, per instance. Behind a load balancer with several instances, move to Postgres or Redis.
@Component
public class RateLimiter {

    private record Window(Instant start, int count) {
    }

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    /** Throws 429 RATE_LIMITED once {@code key} has been used {@code limit} times within {@code per}. */
    public void check(String key, int limit, Duration per) {
        Instant now = Instant.now();
        Window w = windows.compute(key, (k, old) ->
                old == null || old.start().plus(per).isBefore(now) ? new Window(now, 1) : new Window(old.start(), old.count() + 1));
        if (w.count() > limit) {
            long retry = Math.max(1, Duration.between(now, w.start().plus(per)).toSeconds());
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many requests. Try again later.")
                    .withRetryAfter(retry);
        }
        if (windows.size() > 50_000) {
            windows.entrySet().removeIf(e -> e.getValue().start().plus(Duration.ofHours(1)).isBefore(now));
        }
    }
}

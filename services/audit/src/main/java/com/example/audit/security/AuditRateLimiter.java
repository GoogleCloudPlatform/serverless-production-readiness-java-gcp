/*
 * Copyright 2023 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.example.audit.security;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Thread-safe, bounded-memory per-principal fixed-window rate limiter to protect Firestore from
 * write amplification.
 */
@Component
public class AuditRateLimiter {

  private final int maxRequests;
  private final long windowMillis;
  private final int maxTrackedPrincipals;
  private final Clock clock;
  private final Map<String, WindowCounter> buckets = new HashMap<>();

  @Autowired
  public AuditRateLimiter(AuditSecurityProperties properties) {
    this(
        properties.getRateLimit().getMaxRequests(),
        properties.getRateLimit().getWindowSeconds(),
        properties.getRateLimit().getMaxTrackedPrincipals(),
        Clock.systemUTC());
  }

  public AuditRateLimiter(
      int maxRequests, long windowSeconds, int maxTrackedPrincipals, Clock clock) {
    if (maxRequests <= 0) {
      throw new IllegalArgumentException("maxRequests must be positive");
    }
    if (windowSeconds <= 0) {
      throw new IllegalArgumentException("windowSeconds must be positive");
    }
    if (maxTrackedPrincipals <= 0) {
      throw new IllegalArgumentException("maxTrackedPrincipals must be positive");
    }
    this.maxRequests = maxRequests;
    this.windowMillis = Math.multiplyExact(windowSeconds, 1000L);
    this.maxTrackedPrincipals = maxTrackedPrincipals;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  public synchronized RateLimitDecision tryAcquire(String principal) {
    long defaultRetryAfterSeconds = Math.max(1L, windowMillis / 1000L);
    if (principal == null || principal.isBlank()) {
      return new RateLimitDecision(false, defaultRetryAfterSeconds);
    }

    long now = clock.millis();
    WindowCounter counter = buckets.get(principal);

    if (counter != null) {
      long elapsedMillis = Math.max(0L, now - counter.windowStartMillis);
      if (elapsedMillis >= windowMillis) {
        counter.windowStartMillis = now;
        counter.count = 1;
        return new RateLimitDecision(true, 0L);
      }
      if (counter.count < maxRequests) {
        counter.count++;
        return new RateLimitDecision(true, 0L);
      }
      long remainingMillis = Math.max(1000L, windowMillis - elapsedMillis);
      long retryAfterSeconds = (remainingMillis + 999L) / 1000L;
      return new RateLimitDecision(false, retryAfterSeconds);
    }

    if (buckets.size() >= maxTrackedPrincipals) {
      buckets.entrySet().removeIf(entry -> now - entry.getValue().windowStartMillis >= windowMillis);
      if (buckets.size() >= maxTrackedPrincipals) {
        // Fail closed rather than growing unbounded or evicting an active throttled principal.
        return new RateLimitDecision(false, defaultRetryAfterSeconds);
      }
    }

    buckets.put(principal, new WindowCounter(now, 1));
    return new RateLimitDecision(true, 0L);
  }

  synchronized int trackedPrincipalCount() {
    return buckets.size();
  }

  public record RateLimitDecision(boolean allowed, long retryAfterSeconds) {}

  private static final class WindowCounter {
    private long windowStartMillis;
    private int count;

    private WindowCounter(long windowStartMillis, int count) {
      this.windowStartMillis = windowStartMillis;
      this.count = count;
    }
  }
}

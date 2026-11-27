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

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AuditRateLimiterTest {

  private static final class MutableClock extends Clock {
    private final AtomicLong millis;

    private MutableClock(long initialMillis) {
      this.millis = new AtomicLong(initialMillis);
    }

    void advanceSeconds(long seconds) {
      millis.addAndGet(seconds * 1000L);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis.get());
    }
  }

  @Test
  void enforcesPerPrincipalQuotaAndResetsAfterWindow() {
    MutableClock clock = new MutableClock(1_000_000L);
    AuditRateLimiter limiter = new AuditRateLimiter(2, 60, 100, clock);

    assertThat(limiter.tryAcquire("sa-1@proj.iam.gserviceaccount.com").allowed()).isTrue();
    assertThat(limiter.tryAcquire("sa-1@proj.iam.gserviceaccount.com").allowed()).isTrue();

    AuditRateLimiter.RateLimitDecision throttled =
        limiter.tryAcquire("sa-1@proj.iam.gserviceaccount.com");
    assertThat(throttled.allowed()).isFalse();
    assertThat(throttled.retryAfterSeconds()).isBetween(1L, 60L);

    // Different principal retains its own independent quota.
    assertThat(limiter.tryAcquire("sa-2@proj.iam.gserviceaccount.com").allowed()).isTrue();

    // Advance past window -> quota resets.
    clock.advanceSeconds(60);
    assertThat(limiter.tryAcquire("sa-1@proj.iam.gserviceaccount.com").allowed()).isTrue();
  }

  @Test
  void boundsMemoryAndFailsClosedWhenCapacityFullWithoutEvictingActiveQuota() {
    MutableClock clock = new MutableClock(1_000_000L);
    AuditRateLimiter limiter = new AuditRateLimiter(1, 60, 2, clock);

    assertThat(limiter.tryAcquire("sa-1@proj.iam.gserviceaccount.com").allowed()).isTrue();
    assertThat(limiter.tryAcquire("sa-2@proj.iam.gserviceaccount.com").allowed()).isTrue();
    assertThat(limiter.trackedPrincipalCount()).isEqualTo(2);

    // 3rd distinct principal cannot expand the map beyond maxTrackedPrincipals while active.
    assertThat(limiter.tryAcquire("sa-3@proj.iam.gserviceaccount.com").allowed()).isFalse();
    assertThat(limiter.trackedPrincipalCount()).isEqualTo(2);

    // Existing throttled principal remains throttled (was not evicted).
    assertThat(limiter.tryAcquire("sa-1@proj.iam.gserviceaccount.com").allowed()).isFalse();

    // After window expires, stale buckets are reclaimed and new principal is allowed.
    clock.advanceSeconds(61);
    assertThat(limiter.tryAcquire("sa-3@proj.iam.gserviceaccount.com").allowed()).isTrue();
    assertThat(limiter.trackedPrincipalCount()).isEqualTo(1);
  }

  @Test
  void rejectsNullOrBlankPrincipal() {
    AuditRateLimiter limiter = new AuditRateLimiter(5, 60, 10, Clock.systemUTC());

    assertThat(limiter.tryAcquire(null).allowed()).isFalse();
    assertThat(limiter.tryAcquire("   ").allowed()).isFalse();
  }
}

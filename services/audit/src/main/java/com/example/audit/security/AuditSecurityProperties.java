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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Security and rate-limiting configuration for the Audit service.
 *
 * <p>Supports Spring Boot properties ({@code audit.oidc.audience},
 * {@code audit.oidc.allowed-service-accounts}, {@code audit.allowed-service-accounts},
 * {@code audit.rate-limit.*}) and their corresponding environment variables
 * ({@code AUDIT_OIDC_AUDIENCE}, {@code AUDIT_ALLOWED_SERVICE_ACCOUNTS},
 * {@code AUDIT_OIDC_ALLOWED_SERVICE_ACCOUNTS}, {@code AUDIT_RATE_LIMIT_MAX_REQUESTS},
 * {@code AUDIT_RATE_LIMIT_WINDOW_SECONDS}).
 */
@ConfigurationProperties(prefix = "audit")
public class AuditSecurityProperties {

  private final Oidc oidc = new Oidc();
  private List<String> allowedServiceAccounts = new ArrayList<>();
  private final RateLimit rateLimit = new RateLimit();

  public Oidc getOidc() {
    return oidc;
  }

  public List<String> getAllowedServiceAccounts() {
    return allowedServiceAccounts;
  }

  public void setAllowedServiceAccounts(List<String> allowedServiceAccounts) {
    this.allowedServiceAccounts =
        allowedServiceAccounts == null ? new ArrayList<>() : new ArrayList<>(allowedServiceAccounts);
  }

  public RateLimit getRateLimit() {
    return rateLimit;
  }

  public String getEffectiveAudience() {
    String audience = oidc.getAudience();
    return audience == null ? "" : audience.trim();
  }

  public Set<String> getEffectiveAllowedServiceAccounts() {
    Set<String> oidcAccounts = normalizeAccounts(oidc.getAllowedServiceAccounts());
    if (!oidcAccounts.isEmpty()) {
      return oidcAccounts;
    }
    return normalizeAccounts(allowedServiceAccounts);
  }

  private static Set<String> normalizeAccounts(List<String> rawEntries) {
    if (rawEntries == null || rawEntries.isEmpty()) {
      return Set.of();
    }
    Set<String> normalized = new LinkedHashSet<>();
    for (String entry : rawEntries) {
      if (entry == null || entry.isBlank()) {
        continue;
      }
      Arrays.stream(entry.split(","))
          .map(String::trim)
          .filter(s -> !s.isEmpty())
          .map(s -> s.toLowerCase(Locale.ROOT))
          .forEach(normalized::add);
    }
    return Set.copyOf(normalized);
  }

  public static class Oidc {
    private String audience = "";
    private List<String> allowedServiceAccounts = new ArrayList<>();

    public String getAudience() {
      return audience;
    }

    public void setAudience(String audience) {
      this.audience = audience == null ? "" : audience;
    }

    public List<String> getAllowedServiceAccounts() {
      return allowedServiceAccounts;
    }

    public void setAllowedServiceAccounts(List<String> allowedServiceAccounts) {
      this.allowedServiceAccounts =
          allowedServiceAccounts == null ? new ArrayList<>() : new ArrayList<>(allowedServiceAccounts);
    }
  }

  public static class RateLimit {
    private int maxRequests = 60;
    private long windowSeconds = 60;
    private int maxTrackedPrincipals = 1000;

    public int getMaxRequests() {
      return maxRequests;
    }

    public void setMaxRequests(int maxRequests) {
      this.maxRequests = maxRequests;
    }

    public long getWindowSeconds() {
      return windowSeconds;
    }

    public void setWindowSeconds(long windowSeconds) {
      this.windowSeconds = windowSeconds;
    }

    public int getMaxTrackedPrincipals() {
      return maxTrackedPrincipals;
    }

    public void setMaxTrackedPrincipals(int maxTrackedPrincipals) {
      this.maxTrackedPrincipals = maxTrackedPrincipals;
    }
  }
}

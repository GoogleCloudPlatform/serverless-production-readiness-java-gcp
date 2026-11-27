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

import com.google.api.client.json.webtoken.JsonWebSignature;
import com.google.api.client.json.webtoken.JsonWebToken;
import com.google.api.client.util.Clock;
import com.google.auth.oauth2.TokenVerifier;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Fail-closed Google OIDC Bearer token verifier backed by Google's official {@link TokenVerifier}.
 *
 * <p>Enforces RS256 signature verification against Google's OIDC JWKS certificates, strict issuer
 * ({@code https://accounts.google.com} or {@code accounts.google.com}), exact audience match,
 * mandatory non-expired {@code exp} claim, {@code nbf}/{@code iat} temporal bounds,
 * {@code email_verified == true}, and membership in the configured allowed service account list.
 */
@Component
public class GoogleOidcTokenVerifier implements OidcTokenVerifier {

  private static final Logger logger = LoggerFactory.getLogger(GoogleOidcTokenVerifier.class);

  static final String GOOGLE_OAUTH2_CERTS_URL = "https://www.googleapis.com/oauth2/v3/certs";
  private static final Set<String> ALLOWED_ISSUERS =
      Set.of("https://accounts.google.com", "accounts.google.com");
  private static final String REQUIRED_ALGORITHM = "RS256";
  private static final String BEARER_PREFIX = "Bearer ";
  private static final int MAX_TOKEN_LENGTH = 16_384;
  private static final long MAX_CLOCK_SKEW_SECONDS = 60L;

  private final String expectedAudience;
  private final Set<String> allowedServiceAccounts;
  private final TokenVerifier tokenVerifier;
  private final Clock clock;

  @Autowired
  public GoogleOidcTokenVerifier(AuditSecurityProperties properties) {
    this(
        properties.getEffectiveAudience(),
        properties.getEffectiveAllowedServiceAccounts(),
        buildGoogleTokenVerifier(properties.getEffectiveAudience(), Clock.SYSTEM),
        Clock.SYSTEM);
  }

  public GoogleOidcTokenVerifier(
      String expectedAudience,
      Set<String> allowedServiceAccounts,
      TokenVerifier tokenVerifier,
      Clock clock) {
    this.expectedAudience = expectedAudience == null ? "" : expectedAudience.trim();
    this.allowedServiceAccounts =
        allowedServiceAccounts == null
            ? Set.of()
            : allowedServiceAccounts.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    this.clock = clock == null ? Clock.SYSTEM : clock;

    if (this.expectedAudience.isEmpty() || this.allowedServiceAccounts.isEmpty()) {
      logger.warn(
          "Audit OIDC authentication is not fully configured (audience or allowed service accounts"
              + " missing). All POST / requests will be rejected fail-closed with HTTP 503.");
      this.tokenVerifier = null;
    } else {
      this.tokenVerifier = tokenVerifier;
    }
  }

  private static TokenVerifier buildGoogleTokenVerifier(String audience, Clock clock) {
    if (audience == null || audience.isBlank()) {
      return null;
    }
    return TokenVerifier.newBuilder()
        .setAudience(audience.trim())
        .setCertificatesLocation(GOOGLE_OAUTH2_CERTS_URL)
        .setClock(clock)
        .build();
  }

  @Override
  public VerifiedPrincipal verify(String authorizationHeader) {
    if (expectedAudience.isEmpty()
        || allowedServiceAccounts.isEmpty()
        || tokenVerifier == null) {
      logger.error("Rejecting audit request fail-closed: OIDC authentication is not configured");
      throw new OidcAuthenticationException(
          HttpStatus.SERVICE_UNAVAILABLE, "Authentication service is not configured");
    }

    String rawToken = extractBearerToken(authorizationHeader);

    JsonWebSignature jws;
    try {
      jws = tokenVerifier.verify(rawToken);
    } catch (TokenVerifier.VerificationException e) {
      logger.warn(
          "OIDC token verification failed: {}",
          e.getMessage() == null ? "" : e.getMessage().replace('\r', '_').replace('\n', '_'));
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Invalid or expired bearer token");
    } catch (RuntimeException e) {
      logger.warn("OIDC token parsing/verification error: {}", e.getClass().getSimpleName());
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Invalid or expired bearer token");
    }

    if (jws == null || jws.getHeader() == null || jws.getPayload() == null) {
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Invalid or expired bearer token");
    }

    String algorithm = jws.getHeader().getAlgorithm();
    if (!REQUIRED_ALGORITHM.equals(algorithm)) {
      logger.warn("Rejecting OIDC token with unsupported algorithm");
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Invalid or expired bearer token");
    }

    JsonWebToken.Payload payload = jws.getPayload();

    String issuer = payload.getIssuer();
    if (issuer == null || !ALLOWED_ISSUERS.contains(issuer)) {
      logger.warn("Rejecting OIDC token with untrusted issuer");
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Invalid or expired bearer token");
    }

    Object audience = payload.getAudience();
    if (!expectedAudience.equals(audience)) {
      logger.warn("Rejecting OIDC token with mismatched audience");
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Invalid or expired bearer token");
    }

    long nowSeconds = clock.currentTimeMillis() / 1000L;
    Long exp = payload.getExpirationTimeSeconds();
    if (exp == null || exp <= nowSeconds) {
      logger.warn("Rejecting OIDC token that is expired or missing exp claim");
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Invalid or expired bearer token");
    }

    Long nbf = payload.getNotBeforeTimeSeconds();
    if (nbf != null && nbf > nowSeconds + MAX_CLOCK_SKEW_SECONDS) {
      logger.warn("Rejecting OIDC token before its nbf time");
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Invalid or expired bearer token");
    }

    Long iat = payload.getIssuedAtTimeSeconds();
    if (iat != null && iat > nowSeconds + MAX_CLOCK_SKEW_SECONDS) {
      logger.warn("Rejecting OIDC token with future iat claim");
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Invalid or expired bearer token");
    }

    Object emailVerified = payload.get("email_verified");
    if (!Boolean.TRUE.equals(emailVerified)) {
      logger.warn("Rejecting OIDC token with unverified email");
      throw new OidcAuthenticationException(
          HttpStatus.FORBIDDEN, "Caller email is not verified");
    }

    Object emailObj = payload.get("email");
    if (!(emailObj instanceof String rawEmail) || rawEmail.isBlank()) {
      logger.warn("Rejecting OIDC token missing email claim");
      throw new OidcAuthenticationException(
          HttpStatus.FORBIDDEN, "Caller is not authorized");
    }

    String normalizedEmail = rawEmail.trim().toLowerCase(Locale.ROOT);
    if (!allowedServiceAccounts.contains(normalizedEmail)) {
      logger.warn("Rejecting OIDC token from unauthorized principal");
      throw new OidcAuthenticationException(
          HttpStatus.FORBIDDEN, "Caller is not authorized");
    }

    return new VerifiedPrincipal(normalizedEmail, payload.getSubject(), payload.getJwtId());
  }

  private static String extractBearerToken(String authorizationHeader) {
    if (authorizationHeader == null || authorizationHeader.isBlank()) {
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Missing Authorization header");
    }
    if (authorizationHeader.length() <= BEARER_PREFIX.length()
        || !authorizationHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Authorization header must use Bearer scheme");
    }

    String token = authorizationHeader.substring(BEARER_PREFIX.length());
    if (token.isEmpty() || token.length() > MAX_TOKEN_LENGTH || containsWhitespace(token)) {
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Malformed bearer token");
    }

    String[] parts = token.split("\\.", -1);
    if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
      throw new OidcAuthenticationException(
          HttpStatus.UNAUTHORIZED, "Malformed bearer token");
    }

    return token;
  }

  private static boolean containsWhitespace(String value) {
    for (int i = 0; i < value.length(); i++) {
      if (Character.isWhitespace(value.charAt(i))) {
        return true;
      }
    }
    return false;
  }
}

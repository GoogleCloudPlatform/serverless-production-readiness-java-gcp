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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.json.webtoken.JsonWebSignature;
import com.google.api.client.json.webtoken.JsonWebToken;
import com.google.api.client.util.Clock;
import com.google.auth.oauth2.TokenVerifier;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class GoogleOidcTokenVerifierTest {

  private static final JsonFactory JSON_FACTORY = GsonFactory.getDefaultInstance();
  private static final String AUDIENCE = "https://audit-service-uc.a.run.app";
  private static final String ALLOWED_SA = "audit-push@my-project.iam.gserviceaccount.com";
  private static final long FIXED_NOW_SECONDS = 1_750_000_000L;
  private static final Clock FIXED_CLOCK = () -> FIXED_NOW_SECONDS * 1000L;

  private static KeyPair trustedKeyPair;
  private static KeyPair untrustedKeyPair;

  @BeforeAll
  static void generateKeys() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    trustedKeyPair = generator.generateKeyPair();
    untrustedKeyPair = generator.generateKeyPair();
  }

  private GoogleOidcTokenVerifier createVerifier() {
    TokenVerifier tokenVerifier =
        TokenVerifier.newBuilder()
            .setAudience(AUDIENCE)
            .setPublicKey(trustedKeyPair.getPublic())
            .setClock(FIXED_CLOCK)
            .build();
    return new GoogleOidcTokenVerifier(AUDIENCE, Set.of(ALLOWED_SA), tokenVerifier, FIXED_CLOCK);
  }

  private String signToken(PrivateKey privateKey, JsonWebToken.Payload payload) throws Exception {
    JsonWebSignature.Header header =
        new JsonWebSignature.Header().setAlgorithm("RS256").setType("JWT").setKeyId("test-kid");
    return JsonWebSignature.signUsingRsaSha256(privateKey, JSON_FACTORY, header, payload);
  }

  private JsonWebToken.Payload validPayload() {
    JsonWebToken.Payload payload = new JsonWebToken.Payload();
    payload.setIssuer("https://accounts.google.com");
    payload.setAudience(AUDIENCE);
    payload.setSubject("123456789012345678901");
    payload.setIssuedAtTimeSeconds(FIXED_NOW_SECONDS - 60);
    payload.setExpirationTimeSeconds(FIXED_NOW_SECONDS + 3600);
    payload.set("email", ALLOWED_SA);
    payload.set("email_verified", Boolean.TRUE);
    return payload;
  }

  @Test
  void acceptsValidGoogleOidcTokenWithHttpsIssuer() throws Exception {
    String jwt = signToken(trustedKeyPair.getPrivate(), validPayload());

    VerifiedPrincipal principal = createVerifier().verify("Bearer " + jwt);

    assertThat(principal.email()).isEqualTo(ALLOWED_SA);
    assertThat(principal.subject()).isEqualTo("123456789012345678901");
  }

  @Test
  void acceptsValidGoogleOidcTokenWithBareAccountsIssuerAndCaseInsensitiveEmail() throws Exception {
    JsonWebToken.Payload payload = validPayload();
    payload.setIssuer("accounts.google.com");
    payload.set("email", "Audit-Push@My-Project.iam.gserviceaccount.com");
    String jwt = signToken(trustedKeyPair.getPrivate(), payload);

    VerifiedPrincipal principal = createVerifier().verify("Bearer " + jwt);

    assertThat(principal.email()).isEqualTo(ALLOWED_SA);
  }

  @Test
  void rejectsMissingOrBlankAuthorizationHeaderWith401() {
    GoogleOidcTokenVerifier verifier = createVerifier();

    assertThatThrownBy(() -> verifier.verify(null))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);

    assertThatThrownBy(() -> verifier.verify("   "))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void rejectsNonBearerAndMalformedTokensWith401() {
    GoogleOidcTokenVerifier verifier = createVerifier();

    for (String header :
        List.of(
            "Basic dXNlcjpwYXNz",
            "Bearer ",
            "Bearer not-a-jwt",
            "Bearer a.b",
            "Bearer a.b.",
            "Bearer a.b.c.d",
            "Bearer a.b.c trailing",
            "Bearer " + "a".repeat(17_000))) {
      assertThatThrownBy(() -> verifier.verify(header))
          .as("Expected 401 for header: %s", header.substring(0, Math.min(30, header.length())))
          .isInstanceOf(OidcAuthenticationException.class)
          .extracting(e -> ((OidcAuthenticationException) e).getStatus())
          .isEqualTo(HttpStatus.UNAUTHORIZED);
    }
  }

  @Test
  void rejectsAlgNoneUnsignedJwtWith401() {
    String header =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    String payload =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                ("{\"iss\":\"https://accounts.google.com\",\"aud\":\""
                        + AUDIENCE
                        + "\",\"email\":\""
                        + ALLOWED_SA
                        + "\",\"email_verified\":true,\"exp\":"
                        + (FIXED_NOW_SECONDS + 3600)
                        + "}")
                    .getBytes(StandardCharsets.UTF_8));
    String fakeSig =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("fake".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> createVerifier().verify("Bearer " + header + "." + payload + "."))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);

    assertThatThrownBy(
            () -> createVerifier().verify("Bearer " + header + "." + payload + "." + fakeSig))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);

    String hs256Header =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(
            () -> createVerifier().verify("Bearer " + hs256Header + "." + payload + "." + fakeSig))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);

    String es256Header =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"ES256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(
            () -> createVerifier().verify("Bearer " + es256Header + "." + payload + "." + fakeSig))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void rejectsTokenSignedByWrongKeyWith401() throws Exception {
    String jwt = signToken(untrustedKeyPair.getPrivate(), validPayload());

    assertThatThrownBy(() -> createVerifier().verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void rejectsExpiredTokenWith401() throws Exception {
    JsonWebToken.Payload payload = validPayload();
    payload.setExpirationTimeSeconds(FIXED_NOW_SECONDS - 1);
    String jwt = signToken(trustedKeyPair.getPrivate(), payload);

    assertThatThrownBy(() -> createVerifier().verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void rejectsTokenMissingExpirationClaimWith401() throws Exception {
    JsonWebToken.Payload payload = validPayload();
    payload.setExpirationTimeSeconds(null);
    String jwt = signToken(trustedKeyPair.getPrivate(), payload);

    assertThatThrownBy(() -> createVerifier().verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void rejectsTokenWithFutureNbfWith401() throws Exception {
    JsonWebToken.Payload payload = validPayload();
    payload.setNotBeforeTimeSeconds(FIXED_NOW_SECONDS + 300);
    String jwt = signToken(trustedKeyPair.getPrivate(), payload);

    assertThatThrownBy(() -> createVerifier().verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void rejectsWrongAudienceWith401() throws Exception {
    JsonWebToken.Payload payload = validPayload();
    payload.setAudience("https://other-service.a.run.app");
    String jwt = signToken(trustedKeyPair.getPrivate(), payload);

    assertThatThrownBy(() -> createVerifier().verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void rejectsUntrustedIssuerWith401() throws Exception {
    JsonWebToken.Payload payload = validPayload();
    payload.setIssuer("https://accounts.google.com.evil.example");
    String jwt = signToken(trustedKeyPair.getPrivate(), payload);

    assertThatThrownBy(() -> createVerifier().verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void rejectsUnverifiedEmailWith403() throws Exception {
    JsonWebToken.Payload payload = validPayload();
    payload.set("email_verified", Boolean.FALSE);
    String jwt = signToken(trustedKeyPair.getPrivate(), payload);

    assertThatThrownBy(() -> createVerifier().verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.FORBIDDEN);
  }

  @Test
  void rejectsStringEmailVerifiedWith403() throws Exception {
    JsonWebToken.Payload payload = validPayload();
    payload.set("email_verified", "true");
    String jwt = signToken(trustedKeyPair.getPrivate(), payload);

    assertThatThrownBy(() -> createVerifier().verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.FORBIDDEN);
  }

  @Test
  void rejectsUnauthorizedServiceAccountWith403() throws Exception {
    JsonWebToken.Payload payload = validPayload();
    payload.set("email", "attacker@other-project.iam.gserviceaccount.com");
    String jwt = signToken(trustedKeyPair.getPrivate(), payload);

    assertThatThrownBy(() -> createVerifier().verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.FORBIDDEN);
  }

  @Test
  void failsClosedWith503WhenAudienceOrAllowedAccountsMissing() throws Exception {
    String jwt = signToken(trustedKeyPair.getPrivate(), validPayload());

    AuditSecurityProperties emptyProps = new AuditSecurityProperties();
    GoogleOidcTokenVerifier unconfigured = new GoogleOidcTokenVerifier(emptyProps);
    assertThatThrownBy(() -> unconfigured.verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

    AuditSecurityProperties missingAccounts = new AuditSecurityProperties();
    missingAccounts.getOidc().setAudience(AUDIENCE);
    assertThatThrownBy(() -> new GoogleOidcTokenVerifier(missingAccounts).verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

    AuditSecurityProperties missingAudience = new AuditSecurityProperties();
    missingAudience.setAllowedServiceAccounts(List.of(ALLOWED_SA));
    assertThatThrownBy(() -> new GoogleOidcTokenVerifier(missingAudience).verify("Bearer " + jwt))
        .isInstanceOf(OidcAuthenticationException.class)
        .extracting(e -> ((OidcAuthenticationException) e).getStatus())
        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
  }

  @Test
  void propertiesParseCommaSeparatedAllowedServiceAccountsFromBothKeys() {
    AuditSecurityProperties props = new AuditSecurityProperties();
    props.setAllowedServiceAccounts(
        List.of("  SA1@proj.iam.gserviceaccount.com , sa2@proj.iam.gserviceaccount.com "));
    assertThat(props.getEffectiveAllowedServiceAccounts())
        .containsExactlyInAnyOrder(
            "sa1@proj.iam.gserviceaccount.com", "sa2@proj.iam.gserviceaccount.com");

    props.getOidc().setAllowedServiceAccounts(List.of("override@proj.iam.gserviceaccount.com"));
    assertThat(props.getEffectiveAllowedServiceAccounts())
        .containsExactly("override@proj.iam.gserviceaccount.com");
  }
}

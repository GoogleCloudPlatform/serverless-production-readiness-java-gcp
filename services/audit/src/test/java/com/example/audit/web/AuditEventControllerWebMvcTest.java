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
package com.example.audit.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.audit.domain.AuditService;
import com.example.audit.security.AuditRateLimiter;
import com.example.audit.security.GoogleOidcTokenVerifier;
import com.example.audit.security.OidcAuthenticationException;
import com.example.audit.security.OidcTokenVerifier;
import com.example.audit.security.VerifiedPrincipal;
import com.google.api.core.ApiFutures;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.json.webtoken.JsonWebSignature;
import com.google.api.client.json.webtoken.JsonWebToken;
import com.google.api.client.util.Clock;
import com.google.auth.oauth2.TokenVerifier;
import com.google.cloud.Timestamp;
import com.google.cloud.firestore.CollectionReference;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.SetOptions;
import com.google.cloud.firestore.WriteResult;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(AuditEventController.class)
class AuditEventControllerWebMvcTest {

  private static final JsonFactory JSON_FACTORY = GsonFactory.getDefaultInstance();
  private static final String AUDIENCE = "https://audit-service-uc.a.run.app";
  private static final String ALLOWED_SA = "audit-push@my-project.iam.gserviceaccount.com";
  private static final long FIXED_NOW_SECONDS = 1_750_000_000L;
  private static final Clock FIXED_GOOGLE_CLOCK = () -> FIXED_NOW_SECONDS * 1000L;

  private static KeyPair rsaKeyPair;
  private static KeyPair attackerKeyPair;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private AuditService auditService;
  @MockitoBean private OidcTokenVerifier tokenVerifier;
  @MockitoBean private AuditRateLimiter rateLimiter;

  private GoogleOidcTokenVerifier realOidcVerifier;

  @BeforeAll
  static void generateKeys() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    rsaKeyPair = generator.generateKeyPair();
    attackerKeyPair = generator.generateKeyPair();
  }

  @BeforeEach
  void setUp() {
    TokenVerifier googleTokenVerifier =
        TokenVerifier.newBuilder()
            .setAudience(AUDIENCE)
            .setPublicKey(rsaKeyPair.getPublic())
            .setClock(FIXED_GOOGLE_CLOCK)
            .build();
    realOidcVerifier =
        new GoogleOidcTokenVerifier(
            AUDIENCE, Set.of(ALLOWED_SA), googleTokenVerifier, FIXED_GOOGLE_CLOCK);

    // Delegate the mocked OidcTokenVerifier bean to a real cryptographic GoogleOidcTokenVerifier.
    when(tokenVerifier.verify(any()))
        .thenAnswer(inv -> realOidcVerifier.verify(inv.getArgument(0)));
    when(rateLimiter.tryAcquire(anyString()))
        .thenReturn(new AuditRateLimiter.RateLimitDecision(true, 0L));

    WriteResult writeResult = mock(WriteResult.class);
    when(writeResult.getUpdateTime()).thenReturn(Timestamp.now());
    when(auditService.auditQuote(
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenReturn(ApiFutures.immediateFuture(writeResult));
  }

  private String validPayloadJson(String author) throws Exception {
    JSONObject message =
        new JSONObject()
            .put("quote", "Stay hungry, stay foolish")
            .put("author", author)
            .put("book", "Whole Earth Catalog")
            .put("randomId", "quote-uuid-123");
    return new JSONObject().put("message", message).toString();
  }

  private String signToken(KeyPair keyPair, JsonWebToken.Payload payload) throws Exception {
    JsonWebSignature.Header header =
        new JsonWebSignature.Header().setAlgorithm("RS256").setType("JWT").setKeyId("kid-1");
    return JsonWebSignature.signUsingRsaSha256(keyPair.getPrivate(), JSON_FACTORY, header, payload);
  }

  private JsonWebToken.Payload validJwtPayload() {
    JsonWebToken.Payload payload = new JsonWebToken.Payload();
    payload.setIssuer("https://accounts.google.com");
    payload.setAudience(AUDIENCE);
    payload.setSubject("sub-123");
    payload.setIssuedAtTimeSeconds(FIXED_NOW_SECONDS - 10);
    payload.setExpirationTimeSeconds(FIXED_NOW_SECONDS + 3600);
    payload.set("email", ALLOWED_SA);
    payload.set("email_verified", Boolean.TRUE);
    return payload;
  }

  private MockHttpServletRequestBuilder validCloudEventPost(String body) {
    return post("/")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .header("ce-id", "event-123")
        .header("ce-source", "//pubsub.googleapis.com/projects/p/topics/quotes")
        .header("ce-type", "google.cloud.pubsub.topic.v1.messagePublished")
        .header("ce-specversion", "1.0")
        .header("ce-subject", "quotes-audit");
  }

  @Test
  void startEndpointReturnsStarted() throws Exception {
    mockMvc
        .perform(get("/start"))
        .andExpect(status().isOk())
        .andExpect(content().string("AuditController started"));
  }

  @Test
  void missingAuthorizationHeaderReturns401() throws Exception {
    mockMvc
        .perform(validCloudEventPost(validPayloadJson("Mark Twain")))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"));

    verify(auditService, never())
        .auditQuote(any(), any(), any(), any(), any(), any());
  }

  @Test
  void malformedNonBearerInvalidAndExpiredTokensReturn401() throws Exception {
    // Non-Bearer
    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz"))
        .andExpect(status().isUnauthorized());

    // Malformed JWT
    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer not.a.valid.jwt"))
        .andExpect(status().isUnauthorized());

    // Signed by wrong private key
    String forgedJwt = signToken(attackerKeyPair, validJwtPayload());
    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + forgedJwt))
        .andExpect(status().isUnauthorized());

    // Expired JWT
    JsonWebToken.Payload expiredPayload = validJwtPayload();
    expiredPayload.setExpirationTimeSeconds(FIXED_NOW_SECONDS - 5);
    String expiredJwt = signToken(rsaKeyPair, expiredPayload);
    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredJwt))
        .andExpect(status().isUnauthorized());

    verify(auditService, never())
        .auditQuote(any(), any(), any(), any(), any(), any());
  }

  @Test
  void wrongAudienceAndWrongIssuerReturn401() throws Exception {
    JsonWebToken.Payload wrongAud = validJwtPayload();
    wrongAud.setAudience("https://wrong-audience.a.run.app");
    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + signToken(rsaKeyPair, wrongAud)))
        .andExpect(status().isUnauthorized());

    JsonWebToken.Payload wrongIss = validJwtPayload();
    wrongIss.setIssuer("https://evil.example.com");
    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + signToken(rsaKeyPair, wrongIss)))
        .andExpect(status().isUnauthorized());

    verify(auditService, never())
        .auditQuote(any(), any(), any(), any(), any(), any());
  }

  @Test
  void unverifiedEmailAndUnauthorizedServiceAccountReturn403() throws Exception {
    JsonWebToken.Payload unverified = validJwtPayload();
    unverified.set("email_verified", Boolean.FALSE);
    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + signToken(rsaKeyPair, unverified)))
        .andExpect(status().isForbidden());

    JsonWebToken.Payload unauthorizedSa = validJwtPayload();
    unauthorizedSa.set("email", "rogue@other-project.iam.gserviceaccount.com");
    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(
                    HttpHeaders.AUTHORIZATION, "Bearer " + signToken(rsaKeyPair, unauthorizedSa)))
        .andExpect(status().isForbidden());

    verify(auditService, never())
        .auditQuote(any(), any(), any(), any(), any(), any());
  }

  @Test
  void missingServerOidcConfigFailsClosedWith503() throws Exception {
    doThrow(
            new OidcAuthenticationException(
                HttpStatus.SERVICE_UNAVAILABLE, "Authentication service is not configured"))
        .when(tokenVerifier)
        .verify(any());

    String validJwt = signToken(rsaKeyPair, validJwtPayload());
    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isServiceUnavailable());

    verify(auditService, never())
        .auditQuote(any(), any(), any(), any(), any(), any());
  }

  @Test
  void validOidcTokenAndCloudEventSucceedsAndWritesDistinctUuidDocumentsViaCreate()
      throws Exception {
    // Wire a real AuditService backed by a mocked Firestore to verify end-to-end UUID + create().
    Firestore mockFirestore = mock(Firestore.class);
    CollectionReference mockCollection = mock(CollectionReference.class);
    DocumentReference mockDocRef = mock(DocumentReference.class);
    WriteResult writeResult = mock(WriteResult.class);
    when(writeResult.getUpdateTime()).thenReturn(Timestamp.now());
    when(mockFirestore.collection("books")).thenReturn(mockCollection);
    when(mockCollection.document(anyString())).thenReturn(mockDocRef);
    when(mockDocRef.create(any())).thenReturn(ApiFutures.immediateFuture(writeResult));

    AuditService realAuditService = new AuditService(mockFirestore);
    when(auditService.auditQuote(
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenAnswer(
            inv ->
                realAuditService.auditQuote(
                    inv.getArgument(0),
                    inv.getArgument(1),
                    inv.getArgument(2),
                    inv.getArgument(3),
                    inv.getArgument(4),
                    inv.getArgument(5)));

    String validJwt = signToken(rsaKeyPair, validJwtPayload());

    // Two events with the exact same author MUST create two distinct server-generated UUID docs.
    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isOk());

    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isOk());

    ArgumentCaptor<String> docIdCaptor = ArgumentCaptor.forClass(String.class);
    verify(mockCollection, times(2)).document(docIdCaptor.capture());
    List<String> docIds = docIdCaptor.getAllValues();
    assertThat(docIds).hasSize(2);
    assertThat(docIds.get(0)).isNotEqualTo(docIds.get(1));
    assertThat(docIds).doesNotContain("Mark Twain");
    assertThat(UUID.fromString(docIds.get(0))).isNotNull();
    assertThat(UUID.fromString(docIds.get(1))).isNotNull();

    verify(mockDocRef, times(2)).create(any());
    verify(mockDocRef, never()).set(any());
    verify(mockDocRef, never()).set(any(), any(SetOptions.class));
  }

  @Test
  void acceptsCanonicalQuoteIdField() throws Exception {
    String validJwt = signToken(rsaKeyPair, validJwtPayload());
    String payload =
        new JSONObject()
            .put(
                "message",
                new JSONObject()
                    .put("quote", "Canonical quote")
                    .put("author", "Ada Lovelace")
                    .put("book", "Notes")
                    .put("quoteId", "canon-id-99"))
            .toString();

    mockMvc
        .perform(
            validCloudEventPost(payload).header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isOk());

    verify(auditService)
        .auditQuote(
            "Canonical quote", "Ada Lovelace", "Notes", "canon-id-99", "event-123", ALLOWED_SA);
  }

  @Test
  void malformedOrOversizedPayloadsAndMissingHeadersReturn400() throws Exception {
    String validJwt = signToken(rsaKeyPair, validJwtPayload());

    // Invalid JSON
    mockMvc
        .perform(
            validCloudEventPost("{not-json")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isBadRequest());

    // Wrong type for message (previously threw ClassCastException 500)
    mockMvc
        .perform(
            validCloudEventPost("{\"message\":\"not-a-map\"}")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isBadRequest());

    // Wrong type for field inside message
    mockMvc
        .perform(
            validCloudEventPost(
                    "{\"message\":{\"quote\":123,\"author\":\"a\",\"book\":\"b\",\"quoteId\":\"1\"}}")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isBadRequest());

    // Oversized quote field (> 2000 chars)
    String oversizedQuote =
        new JSONObject()
            .put(
                "message",
                new JSONObject()
                    .put("quote", "x".repeat(2500))
                    .put("author", "author")
                    .put("book", "book")
                    .put("quoteId", "id-1"))
            .toString();
    mockMvc
        .perform(
            validCloudEventPost(oversizedQuote)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isBadRequest());

    // Oversized raw body (> 16 KB)
    String oversizedBody =
        new JSONObject()
            .put(
                "message",
                new JSONObject()
                    .put("quote", "q")
                    .put("author", "a")
                    .put("book", "b")
                    .put("quoteId", "1")
                    .put("padding", "p".repeat(17_000)))
            .toString();
    mockMvc
        .perform(
            validCloudEventPost(oversizedBody)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isBadRequest());

    // Missing ce-subject header
    mockMvc
        .perform(
            post("/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt)
                .header("ce-id", "event-123")
                .header("ce-source", "src")
                .header("ce-type", "type")
                .header("ce-specversion", "1.0"))
        .andExpect(status().isBadRequest());

    verify(auditService, never())
        .auditQuote(any(), any(), any(), any(), any(), any());
  }

  @Test
  void rateLimitExceededReturns429WithRetryAfter() throws Exception {
    when(rateLimiter.tryAcquire(ALLOWED_SA))
        .thenReturn(new AuditRateLimiter.RateLimitDecision(true, 0L))
        .thenReturn(new AuditRateLimiter.RateLimitDecision(false, 42L));

    String validJwt = signToken(rsaKeyPair, validJwtPayload());

    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isOk());

    mockMvc
        .perform(
            validCloudEventPost(validPayloadJson("Mark Twain"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "42"));

    verify(auditService, times(1))
        .auditQuote(any(), any(), any(), any(), any(), any());
  }

  @Test
  void firestoreFailureReturns503WithoutLeakingExceptionMessage() throws Exception {
    when(auditService.auditQuote(
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenThrow(
            new StatusRuntimeException(
                Status.PERMISSION_DENIED.withDescription("INTERNAL_SECRET_DETAIL")));

    String validJwt = signToken(rsaKeyPair, validJwtPayload());

    String responseBody =
        mockMvc
            .perform(
                validCloudEventPost(validPayloadJson("Mark Twain"))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + validJwt))
            .andExpect(status().isServiceUnavailable())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(responseBody).doesNotContain("INTERNAL_SECRET_DETAIL");
  }
}

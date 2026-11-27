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

import com.example.audit.actuator.StartupCheck;
import com.example.audit.domain.AuditService;
import com.example.audit.security.AuditRateLimiter;
import com.example.audit.security.OidcAuthenticationException;
import com.example.audit.security.OidcTokenVerifier;
import com.example.audit.security.VerifiedPrincipal;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.core.ApiFuture;
import com.google.api.gax.rpc.PermissionDeniedException;
import com.google.cloud.firestore.WriteResult;
import io.grpc.StatusRuntimeException;
import java.text.SimpleDateFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import javax.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Controller to handle authenticated Pub/Sub / Eventarc Audit data persist requests.
 */
@RestController
public class AuditEventController {
  private static final Logger logger = LoggerFactory.getLogger(AuditEventController.class);

  private static final List<String> REQUIRED_CLOUDEVENT_HEADERS =
      List.of("ce-id", "ce-source", "ce-type", "ce-specversion", "ce-subject");
  private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

  private static final int MAX_BODY_LENGTH = 16_384;
  private static final int MAX_HEADER_LENGTH = 512;
  private static final int MAX_QUOTE_LENGTH = 2_000;
  private static final int MAX_AUTHOR_LENGTH = 256;
  private static final int MAX_BOOK_LENGTH = 512;
  private static final int MAX_QUOTE_ID_LENGTH = 128;

  private final AuditService eventService;
  private final OidcTokenVerifier tokenVerifier;
  private final AuditRateLimiter rateLimiter;
  private final ObjectMapper objectMapper;

  public AuditEventController(
      AuditService eventService,
      OidcTokenVerifier tokenVerifier,
      AuditRateLimiter rateLimiter,
      ObjectMapper objectMapper) {
    this.eventService = eventService;
    this.tokenVerifier = tokenVerifier;
    this.rateLimiter = rateLimiter;
    this.objectMapper = objectMapper;
  }

  @PostConstruct
  public void init() {
    logger.info(
        "AuditApplication: AuditController Post Construct Initializer {}",
        new SimpleDateFormat("HH:mm:ss.SSS").format(new java.util.Date(System.currentTimeMillis())));
    logger.info("AuditApplication: AuditController Post Construct - StartupCheck can be enabled");

    StartupCheck.up();
  }

  @GetMapping("start")
  String start() {
    logger.info(
        "AuditApplication: AuditController - Executed start endpoint request {}",
        new SimpleDateFormat("HH:mm:ss.SSS").format(new java.util.Date(System.currentTimeMillis())));
    return "AuditController started";
  }

  @PostMapping(value = {"/", ""})
  public ResponseEntity<String> receiveMessage(
      @RequestHeader HttpHeaders headers, @RequestBody(required = false) String rawBody) {
    // 1. Fail-closed OIDC authentication and service-account authorization BEFORE any body parsing.
    VerifiedPrincipal principal;
    try {
      principal = tokenVerifier.verify(headers.getFirst(HttpHeaders.AUTHORIZATION));
    } catch (OidcAuthenticationException e) {
      ResponseEntity.BodyBuilder response = ResponseEntity.status(e.getStatus());
      if (e.getStatus() == HttpStatus.UNAUTHORIZED) {
        response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
      }
      return response.body(e.getClientMessage());
    }

    // 2. Per-caller rate limiting to mitigate Firestore write amplification.
    AuditRateLimiter.RateLimitDecision rateLimitDecision = rateLimiter.tryAcquire(principal.email());
    if (!rateLimitDecision.allowed()) {
      logger.warn("Rate limit exceeded for principal {}", principal.email());
      return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
          .header(HttpHeaders.RETRY_AFTER, String.valueOf(rateLimitDecision.retryAfterSeconds()))
          .body("Rate limit exceeded");
    }

    // 3. Validate Content-Type and body size before deserialization.
    MediaType contentType = headers.getContentType();
    if (contentType != null
        && !(contentType.isConcrete()
            && MediaType.APPLICATION_JSON.equalsTypeAndSubtype(contentType))) {
      return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
          .body("Content-Type must be application/json");
    }
    if (rawBody == null || rawBody.isBlank()) {
      return ResponseEntity.badRequest().body("Request body is required");
    }
    if (rawBody.length() > MAX_BODY_LENGTH) {
      return ResponseEntity.badRequest().body("Request body exceeds maximum allowed size");
    }

    // 4. Validate required CloudEvent headers (never logging Authorization or raw payloads).
    for (String field : REQUIRED_CLOUDEVENT_HEADERS) {
      String value = headers.getFirst(field);
      if (!isValidHeaderValue(value)) {
        return ResponseEntity.badRequest().body("Missing or invalid expected header: " + field);
      }
    }
    String ceId = headers.getFirst("ce-id").trim();

    // 5. Parse JSON and strictly validate message payload fields without unchecked casts.
    Map<String, Object> body;
    try {
      body = objectMapper.readValue(rawBody, MAP_TYPE);
    } catch (JsonProcessingException e) {
      return ResponseEntity.badRequest().body("Invalid JSON request body");
    }
    if (body == null) {
      return ResponseEntity.badRequest().body("Request body must be a JSON object");
    }

    Object messageObj = body.get("message");
    if (!(messageObj instanceof Map<?, ?> messageMap)) {
      return ResponseEntity.badRequest().body("Missing or invalid 'message' object");
    }

    String quote = extractValidatedString(messageMap, "quote", MAX_QUOTE_LENGTH);
    if (quote == null) {
      return ResponseEntity.badRequest().body("Invalid or missing 'quote' field");
    }
    String author = extractValidatedString(messageMap, "author", MAX_AUTHOR_LENGTH);
    if (author == null) {
      return ResponseEntity.badRequest().body("Invalid or missing 'author' field");
    }
    String book = extractValidatedString(messageMap, "book", MAX_BOOK_LENGTH);
    if (book == null) {
      return ResponseEntity.badRequest().body("Invalid or missing 'book' field");
    }

    // Support canonical 'quoteId' as well as legacy 'randomId' payload key.
    String quoteId =
        messageMap.get("quoteId") != null
            ? extractValidatedString(messageMap, "quoteId", MAX_QUOTE_ID_LENGTH)
            : extractValidatedString(messageMap, "randomId", MAX_QUOTE_ID_LENGTH);
    if (quoteId == null) {
      return ResponseEntity.badRequest().body("Invalid or missing 'quoteId'/'randomId' field");
    }

    // 6. Persist append-only audit record in Firestore.
    try {
      ApiFuture<WriteResult> writeResult =
          eventService.auditQuote(quote, author, book, quoteId, ceId, principal.email());
      WriteResult result = writeResult.get();
      String msg = String.format("Book metadata saved in Firestore at %s", result.getUpdateTime());
      logger.info(
          "Saved audit record for eventId={} principal={}",
          sanitizeForLog(ceId),
          sanitizeForLog(principal.email()));
      return ResponseEntity.ok(msg);
    } catch (IllegalArgumentException e) {
      logger.warn("Rejected invalid audit event payload: {}", e.getMessage());
      return ResponseEntity.badRequest().body("Invalid audit event payload");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      logger.error("Interrupted while persisting audit record to Firestore", e);
      return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
          .body("Audit persistence interrupted");
    } catch (PermissionDeniedException | StatusRuntimeException e) {
      logger.error("Cannot access Firestore service while persisting audit record", e);
      return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
          .body("Failed to persist audit record");
    } catch (ExecutionException | RuntimeException e) {
      logger.error("Unexpected failure persisting audit record to Firestore", e);
      return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
          .body("Failed to persist audit record");
    }
  }

  private static boolean isValidHeaderValue(String value) {
    if (value == null || value.isBlank() || value.length() > MAX_HEADER_LENGTH) {
      return false;
    }
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '\r' || c == '\n' || c == '\0') {
        return false;
      }
    }
    return true;
  }

  private static String extractValidatedString(
      Map<?, ?> map, String key, int maxLength) {
    Object raw = map.get(key);
    if (!(raw instanceof String value)) {
      return null;
    }
    String trimmed = value.trim();
    if (trimmed.isEmpty() || trimmed.length() > maxLength) {
      return null;
    }
    return trimmed;
  }

  private static String sanitizeForLog(String value) {
    if (value == null) {
      return "";
    }
    return value.replace('\r', '_').replace('\n', '_');
  }
}

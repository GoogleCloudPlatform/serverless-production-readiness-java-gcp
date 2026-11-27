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
package com.example.audit.domain;

import com.google.api.core.ApiFuture;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreOptions;
import com.google.cloud.firestore.WriteResult;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Audit Domain service to persist append-only Audit Data in Firestore.
 */
@Service
public class AuditService {

  private static final String AUDIT_COLLECTION = "books";

  private final FirestoreOptions firestoreOptions;
  private final Firestore firestore;

  public AuditService() {
    this.firestoreOptions = FirestoreOptions.getDefaultInstance();
    this.firestore = firestoreOptions.getService();
  }

  public AuditService(FirestoreOptions firestoreOptions, Firestore firestore) {
    this.firestoreOptions = firestoreOptions;
    this.firestore = firestore;
  }

  public AuditService(Firestore firestore) {
    this.firestoreOptions = null;
    this.firestore = firestore;
  }

  public ApiFuture<WriteResult> auditQuote(
      String quote, String author, String book, String quoteId) {
    return auditQuote(quote, author, book, quoteId, null, null);
  }

  public ApiFuture<WriteResult> auditQuote(
      String quote,
      String author,
      String book,
      String quoteId,
      String eventId,
      String principal) {
    requireNonBlank(quote, "quote");
    requireNonBlank(author, "author");
    requireNonBlank(book, "book");
    requireNonBlank(quoteId, "quoteId");

    // Always generate a server-side UUID document ID and use append-only create() so callers can
    // never overwrite existing documents in the collection.
    String auditId = UUID.randomUUID().toString();
    DocumentReference doc = firestore.collection(AUDIT_COLLECTION).document(auditId);

    Date now = new Date();
    Map<String, Object> data = new HashMap<>();
    data.put("auditId", auditId);
    data.put("timestamp", now);
    data.put("created", now);
    data.put("quote", quote);
    data.put("author", author);
    data.put("book", book);
    data.put("quoteId", quoteId);
    if (eventId != null && !eventId.isBlank()) {
      data.put("eventId", eventId);
    }
    if (principal != null && !principal.isBlank()) {
      data.put("principal", principal);
    }

    return doc.create(data);
  }

  private static void requireNonBlank(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("Missing required field: " + fieldName);
    }
  }
}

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.api.core.ApiFuture;
import com.google.api.core.ApiFutures;
import com.google.cloud.Timestamp;
import com.google.cloud.firestore.CollectionReference;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.SetOptions;
import com.google.cloud.firestore.WriteResult;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AuditServiceTest {

  private Firestore firestore;
  private CollectionReference collection;
  private DocumentReference docRef;
  private AuditService auditService;

  @BeforeEach
  void setUp() {
    firestore = mock(Firestore.class);
    collection = mock(CollectionReference.class);
    docRef = mock(DocumentReference.class);

    WriteResult writeResult = mock(WriteResult.class);
    when(writeResult.getUpdateTime()).thenReturn(Timestamp.now());

    when(firestore.collection("books")).thenReturn(collection);
    when(collection.document(anyString())).thenReturn(docRef);
    when(docRef.create(any())).thenReturn(ApiFutures.immediateFuture(writeResult));

    auditService = new AuditService(firestore);
  }

  @Test
  @SuppressWarnings("unchecked")
  void createsAppendOnlyUuidDocumentNeverUsingAuthorAsDocumentId() throws Exception {
    String maliciousAuthor = "existing-victim-doc-id";
    String quoteId = "quote-123";
    String eventId = "ce-event-456";
    String principal = "audit-push@my-project.iam.gserviceaccount.com";

    ApiFuture<WriteResult> future =
        auditService.auditQuote("A test quote", maliciousAuthor, "Test Book", quoteId, eventId, principal);
    assertThat(future.get().getUpdateTime()).isNotNull();

    ArgumentCaptor<String> docIdCaptor = ArgumentCaptor.forClass(String.class);
    verify(collection).document(docIdCaptor.capture());
    String docId = docIdCaptor.getValue();

    // Must be a valid server-generated UUID, never the caller-supplied author or quoteId.
    assertThat(UUID.fromString(docId).toString()).isEqualTo(docId);
    assertThat(docId).isNotEqualTo(maliciousAuthor);
    assertThat(docId).isNotEqualTo(quoteId);
    assertThat(docId).isNotEqualTo(eventId);

    // Must use append-only create(), NEVER set() or set(..., SetOptions.merge()).
    ArgumentCaptor<Map<String, Object>> dataCaptor = ArgumentCaptor.forClass(Map.class);
    verify(docRef).create(dataCaptor.capture());
    verify(docRef, never()).set(any());
    verify(docRef, never()).set(any(), any(SetOptions.class));

    Map<String, Object> stored = dataCaptor.getValue();
    assertThat(stored.get("auditId")).isEqualTo(docId);
    assertThat(stored.get("author")).isEqualTo(maliciousAuthor);
    assertThat(stored.get("quote")).isEqualTo("A test quote");
    assertThat(stored.get("book")).isEqualTo("Test Book");
    assertThat(stored.get("quoteId")).isEqualTo(quoteId);
    assertThat(stored.get("eventId")).isEqualTo(eventId);
    assertThat(stored.get("principal")).isEqualTo(principal);
    assertThat(stored.get("timestamp")).isInstanceOf(Date.class);
  }

  @Test
  void twoEventsForSameAuthorCreateDistinctAuditRecordsAndNeverOverwrite() {
    auditService.auditQuote("First quote", "Mark Twain", "Book 1", "q-1", "ev-1", "sa@p.iam");
    auditService.auditQuote("Second quote", "Mark Twain", "Book 2", "q-2", "ev-2", "sa@p.iam");

    ArgumentCaptor<String> docIdCaptor = ArgumentCaptor.forClass(String.class);
    verify(collection, times(2)).document(docIdCaptor.capture());
    List<String> docIds = docIdCaptor.getAllValues();

    assertThat(docIds).hasSize(2);
    assertThat(docIds.get(0)).isNotEqualTo(docIds.get(1));
    assertThat(docIds).doesNotContain("Mark Twain");
    assertThat(UUID.fromString(docIds.get(0))).isNotNull();
    assertThat(UUID.fromString(docIds.get(1))).isNotNull();

    verify(docRef, times(2)).create(any());
    verify(docRef, never()).set(any(), any(SetOptions.class));
  }

  @Test
  void rejectsBlankFieldsWithoutTouchingFirestore() {
    assertThatThrownBy(() -> auditService.auditQuote(" ", "author", "book", "id"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> auditService.auditQuote("quote", "", "book", "id"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> auditService.auditQuote("quote", "author", null, "id"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> auditService.auditQuote("quote", "author", "book", " "))
        .isInstanceOf(IllegalArgumentException.class);

    verify(firestore, never()).collection(anyString());
  }
}

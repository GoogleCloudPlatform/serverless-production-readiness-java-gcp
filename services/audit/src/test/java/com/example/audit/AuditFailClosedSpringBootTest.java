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
package com.example.audit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.audit.domain.AuditService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Verifies that the real Spring Boot context (with the real GoogleOidcTokenVerifier bean) starts
 * cleanly and fails closed with HTTP 503 when OIDC audience / allowed service accounts are not
 * configured.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class AuditFailClosedSpringBootTest {

  @Autowired private MockMvc mockMvc;

  @MockitoBean private AuditService auditService;

  @Test
  void postFailsClosedWith503WhenOidcConfigNotProvided() throws Exception {
    String body =
        """
        {
          "message": {
            "quote": "forged quote",
            "author": "victim-doc",
            "book": "book",
            "quoteId": "id-1"
          }
        }
        """;

    mockMvc
        .perform(
            post("/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("ce-id", "ev-1")
                .header("ce-source", "src")
                .header("ce-type", "type")
                .header("ce-specversion", "1.0")
                .header("ce-subject", "subj"))
        .andExpect(status().isServiceUnavailable());

    verify(auditService, never()).auditQuote(any(), any(), any(), any());
    verify(auditService, never()).auditQuote(any(), any(), any(), any(), any(), any());
  }
}

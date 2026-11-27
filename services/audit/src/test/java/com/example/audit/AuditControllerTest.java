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
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.audit.security.OidcAuthenticationException;
import com.example.audit.security.OidcTokenVerifier;
import com.example.audit.security.VerifiedPrincipal;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(webEnvironment = WebEnvironment.MOCK)
@AutoConfigureMockMvc
public class AuditControllerTest {
  private static final String AUTH_HEADER = "Bearer valid-test-token";

  @Autowired private MockMvc mockMvc;

  @MockitoBean private OidcTokenVerifier tokenVerifier;

  String mockBody;

  @BeforeEach
  public void setup() throws JSONException {
    when(tokenVerifier.verify(any()))
        .thenAnswer(
            inv -> {
              String header = inv.getArgument(0);
              if (AUTH_HEADER.equals(header)) {
                return new VerifiedPrincipal(
                    "audit-push@test-project.iam.gserviceaccount.com", "sub-1", "jti-1");
              }
              throw new OidcAuthenticationException(
                  HttpStatus.UNAUTHORIZED, "Invalid or missing bearer token");
            });

    JSONObject message =
        new JSONObject()
            .put("quote", "test quote")
            .put("author", "anonymous")
            .put("book", "new book")
            .put("randomId", UUID.randomUUID().toString())
            .put("attributes", new JSONObject());
    mockBody = new JSONObject().put("message", message).toString();
  }

  @Test
  @DisplayName("Unauthenticated request is rejected with 401")
  public void unauthenticatedRequestRejected() throws Exception {
    mockMvc
        .perform(
            post("/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mockBody)
                .header("ce-id", "test id")
                .header("ce-source", "test source")
                .header("ce-type", "test type")
                .header("ce-specversion", "test specversion")
                .header("ce-subject", "test subject"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("Test with empty request body")
  public void addEmptyBody() throws Exception {
    mockMvc
        .perform(post("/").header(HttpHeaders.AUTHORIZATION, AUTH_HEADER))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("Test with no message added to the POST request")
  public void addNoMessage() throws Exception {
    mockMvc
        .perform(
            post("/")
                .header(HttpHeaders.AUTHORIZATION, AUTH_HEADER)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .header("ce-id", "test")
                .header("ce-source", "test")
                .header("ce-type", "test")
                .header("ce-specversion", "test")
                .header("ce-subject", "test"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("Test with an invalid Mime type")
  public void addInvalidMimetype() throws Exception {
    mockMvc
        .perform(
            post("/")
                .header(HttpHeaders.AUTHORIZATION, AUTH_HEADER)
                .contentType(MediaType.TEXT_HTML)
                .content(mockBody))
        .andExpect(status().isUnsupportedMediaType());
  }

  @Test
  @DisplayName("Test with missing required headers")
  public void missingRequiredHeaders() throws Exception {
    mockMvc
        .perform(
            post("/")
                .header(HttpHeaders.AUTHORIZATION, AUTH_HEADER)
                .contentType(MediaType.APPLICATION_JSON)
                .content(mockBody)
                .header("ce-source", "test")
                .header("ce-type", "test")
                .header("ce-specversion", "test")
                .header("ce-subject", "test"))
        .andExpect(status().isBadRequest());

    mockMvc
        .perform(
            post("/")
                .header(HttpHeaders.AUTHORIZATION, AUTH_HEADER)
                .contentType(MediaType.APPLICATION_JSON)
                .content(mockBody)
                .header("ce-id", "test")
                .header("ce-source", "test")
                .header("ce-type", "test")
                .header("ce-specversion", "test"))
        .andExpect(status().isBadRequest());
  }
}

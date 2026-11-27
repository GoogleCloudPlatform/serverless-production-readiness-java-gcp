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

import org.springframework.http.HttpStatus;

/**
 * Exception raised when OIDC authentication or authorization fails.
 */
public class OidcAuthenticationException extends RuntimeException {

  private final HttpStatus status;
  private final String clientMessage;

  public OidcAuthenticationException(HttpStatus status, String clientMessage) {
    super(clientMessage);
    this.status = status;
    this.clientMessage = clientMessage;
  }

  public HttpStatus getStatus() {
    return status;
  }

  public String getClientMessage() {
    return clientMessage;
  }
}
